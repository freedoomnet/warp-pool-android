package mobileapi

import (
	"bufio"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"os"
	"strings"
	"sync"

	"io.github.warppool/core/warpscoutcore"
)

// ProgressListener receives line-by-line stdout output (e.g., -stream-json events) from warpscout.
type ProgressListener interface {
	OnLine(line string)
}

var runMu sync.Mutex

// CancelCurrent cancels an active scan/find-junk operation if one is running.
func CancelCurrent() {
	warpscoutcore.CancelActive()
}

func tailLines(s string, maxLines int, maxChars int) string {
	lines := strings.Split(s, "\n")
	var nonEmpty []string
	for _, line := range lines {
		t := strings.TrimSpace(line)
		if t != "" {
			nonEmpty = append(nonEmpty, t)
		}
	}
	if len(nonEmpty) > maxLines {
		nonEmpty = nonEmpty[len(nonEmpty)-maxLines:]
	}
	out := strings.Join(nonEmpty, " | ")
	if len(out) > maxChars {
		out = out[len(out)-maxChars:]
	}
	return out
}

// RunArgs executes warpscoutcore.RunCLI() with the provided JSON array of CLI arguments
// (excluding argv[0]), streaming stdout lines to listener and returning captured stdout/stderr.
func RunArgs(argsJson string, tmpDir string, listener ProgressListener) (res string, err error) {
	runMu.Lock()
	defer runMu.Unlock()

	var cliArgs []string
	if err := json.Unmarshal([]byte(argsJson), &cliArgs); err != nil {
		return "", fmt.Errorf("invalid argsJson: %w", err)
	}

	if tmpDir != "" {
		_ = os.Setenv("TMPDIR", tmpDir)
	}
	_ = os.Setenv("NO_COLOR", "1")

	origArgs := os.Args
	origStdout := os.Stdout
	origStderr := os.Stderr
	defer func() {
		os.Args = origArgs
		os.Stdout = origStdout
		os.Stderr = origStderr
	}()

	flag.CommandLine = flag.NewFlagSet("warpscout", flag.ContinueOnError)
	os.Args = append([]string{"warpscout"}, cliArgs...)

	rOut, wOut, pipeErr := os.Pipe()
	if pipeErr != nil {
		return "", pipeErr
	}
	os.Stdout = wOut
	os.Stderr = wOut

	var outBuf strings.Builder
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		scanner := bufio.NewScanner(rOut)
		scanner.Buffer(make([]byte, 64*1024), 2*1024*1024)
		for scanner.Scan() {
			line := scanner.Text()
			outBuf.WriteString(line)
			outBuf.WriteByte('\n')
			if listener != nil {
				listener.OnLine(line)
			}
		}
		_, _ = io.Copy(io.Discard, rOut)
		_ = rOut.Close()
	}()

	var exitCode int
	var panicErr error
	func() {
		defer func() {
			if rec := recover(); rec != nil {
				if v, ok := rec.(warpscoutcore.ExitError); ok {
					exitCode = v.Code
				} else {
					exitCode = -1
					panicErr = fmt.Errorf("warpscout panic: %v", rec)
				}
			}
		}()
		warpscoutcore.RunCLI()
	}()

	_ = wOut.Close()
	wg.Wait()

	res = outBuf.String()
	if panicErr != nil {
		tail := tailLines(res, 3, 500)
		if tail != "" {
			err = fmt.Errorf("%v: %s", panicErr, tail)
		} else {
			err = panicErr
		}
	} else if exitCode != 0 {
		tail := tailLines(res, 3, 500)
		if tail != "" {
			err = fmt.Errorf("warpscout exited with code %d: %s", exitCode, tail)
		} else {
			err = fmt.Errorf("warpscout exited with code %d", exitCode)
		}
	}
	return res, err
}
