package vps

import (
	"bufio"
	"context"
	"embed"
	"errors"
	"fmt"
	"io"
	"regexp"
	"sort"
	"strings"

	"golang.org/x/crypto/ssh"
)

// The scripts run on the VPS. The Android app runs these same files: they
// are packed into it from here (see vps/build.gradle.kts).
//
//go:embed remote/*.sh
var scripts embed.FS

// takeIn has the shell read the whole script before any of it runs, and then
// gives what it runs an empty input: a program that read its input would
// otherwise eat the rest of the script.
const takeIn = `bash -c 'script="$(cat)"; exec </dev/null; eval "$script"'`

func quote(s string) string { return "'" + strings.ReplaceAll(s, "'", `'\''`) + "'" }

// failed is a script that did not come to a good end.
type failed struct {
	last  []string
	cause error
}

func (e *failed) Error() string {
	if len(e.last) > 0 {
		return strings.Join(e.last, "\n")
	}
	return e.cause.Error()
}
func (e *failed) Unwrap() error { return e.cause }

var (
	saidShape = regexp.MustCompile(`^([a-z][a-z-]*)=(.*)$`)
	colours   = regexp.MustCompile("\x1b\\[[0-9;]*m")
)

// run has the machine run remote/<name>.sh with vars set, and returns the
// name=value lines it said. Every other line goes to heard, if given. sudo
// is for a user who is not root.
func run(ctx context.Context, c *ssh.Client, name string, sudo bool, vars map[string]string, heard func(string)) (map[string]string, error) {
	script, err := scripts.ReadFile("remote/" + name + ".sh")
	if err != nil {
		return nil, err
	}
	var in strings.Builder
	names := make([]string, 0, len(vars))
	for k := range vars {
		names = append(names, k)
	}
	sort.Strings(names)
	for _, k := range names {
		fmt.Fprintf(&in, "%s=%s\n", k, quote(vars[k]))
	}
	in.Write(script)

	s, err := c.NewSession()
	if err != nil {
		return nil, err
	}
	defer s.Close()
	stop := context.AfterFunc(ctx, func() { s.Close() })
	defer stop()
	s.Stdin = strings.NewReader(in.String())
	return hear(ctx, s, takeIn, sudo, heard)
}

// send has the machine unpack a .tar.gz, which write writes, and returns the
// directory it is in.
func send(ctx context.Context, c *ssh.Client, sudo bool, write func(io.Writer) error) (string, error) {
	script, err := scripts.ReadFile("remote/receive.sh")
	if err != nil {
		return "", err
	}
	s, err := c.NewSession()
	if err != nil {
		return "", err
	}
	defer s.Close()
	stop := context.AfterFunc(ctx, func() { s.Close() })
	defer stop()
	in, w := io.Pipe()
	defer in.Close()
	s.Stdin = in
	go func() { w.CloseWithError(write(w)) }()
	said, err := hear(ctx, s, "bash -c "+quote(string(script)), sudo, nil)
	if err == nil && said["dir"] == "" {
		err = errors.New("the VPS did not say where it put what it was sent")
	}
	return said["dir"], err
}

// hear runs command in s and takes in what it says; see run.
func hear(ctx context.Context, s *ssh.Session, command string, sudo bool, heard func(string)) (map[string]string, error) {
	out, w := io.Pipe()
	s.Stdout, s.Stderr = w, w
	if sudo {
		command = "sudo -n " + command
	}
	go func() { w.CloseWithError(s.Run(command)) }()

	said := map[string]string{}
	var last []string
	lines := bufio.NewReader(out)
	for {
		line, err := lines.ReadString('\n')
		if text := strings.TrimSpace(colours.ReplaceAllString(line, "")); text != "" {
			if m := saidShape.FindStringSubmatch(text); m != nil {
				said[m[1]] = m[2]
			} else {
				if last = append(last, text); len(last) > 6 {
					last = last[1:]
				}
				if heard != nil {
					heard(text)
				}
			}
		}
		if errors.Is(err, io.EOF) {
			return said, nil
		}
		if err != nil {
			if ctx.Err() != nil {
				return said, ctx.Err()
			}
			return said, &failed{last: last, cause: err}
		}
	}
}

// isRoot reports whether we are root there; and if not, whether sudo makes us
// so without asking for a password.
func isRoot(c *ssh.Client) (root, sudo bool, err error) {
	try := func(command string) (string, error) {
		s, err := c.NewSession()
		if err != nil {
			return "", err
		}
		defer s.Close()
		out, err := s.Output(command)
		return strings.TrimSpace(string(out)), err
	}
	id, err := try("id -u")
	if err != nil {
		return false, false, err
	}
	if id == "0" {
		return true, false, nil
	}
	id, _ = try("sudo -n id -u")
	return false, id == "0", nil
}
