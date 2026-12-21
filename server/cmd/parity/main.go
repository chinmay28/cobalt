// Command parity checks that the Android app and the web app are kept in
// step: that docs/FEATURES.md has no gap between them that it does not
// explain, and, given --base, that the commits since then which touch either
// app have accounted for themselves in it. See package parity for the rules.
//
//	go run ./cmd/parity                      the list alone
//	go run ./cmd/parity --base origin/main   and the commits since origin/main
//
// It is run from anywhere inside the repository, by CI on every pull request.
package main

import (
	"flag"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"

	"github.com/chinmay28/cobalt/server/internal/parity"
)

func main() {
	base := flag.String("base", "", "also check the commits since this one (a branch, tag or commit)")
	flag.Parse()
	problems, err := check(*base)
	if err != nil {
		fmt.Fprintln(os.Stderr, "parity:", err)
		os.Exit(2)
	}
	if len(problems) > 0 {
		for _, p := range problems {
			fmt.Fprintln(os.Stderr, "parity:", p)
		}
		os.Exit(1)
	}
	fmt.Println("parity: the two apps are in step, or say why not")
}

func check(base string) ([]string, error) {
	top, err := git("", "rev-parse", "--show-toplevel")
	if err != nil {
		return nil, err
	}
	top = strings.TrimSpace(top)
	text, err := os.ReadFile(filepath.Join(top, filepath.FromSlash(parity.List)))
	if err != nil {
		return nil, err
	}
	features, err := parity.Parse(string(text))
	if err != nil {
		return nil, fmt.Errorf("%s: %w", parity.List, err)
	}
	var problems []string
	for _, gap := range parity.Gaps(features) {
		problems = append(problems, parity.List+", "+gap)
	}
	if base == "" {
		return problems, nil
	}
	// Three dots: what this branch changed, not what the base did meanwhile.
	files, err := git(top, "diff", "--name-only", base+"...HEAD")
	if err != nil {
		return nil, err
	}
	messages, err := git(top, "log", "--format=%B%x00", base+"..HEAD")
	if err != nil {
		return nil, err
	}
	if why := parity.Unaccounted(strings.Split(strings.TrimSpace(files), "\n"), strings.Split(messages, "\x00")); why != "" {
		problems = append(problems, why)
	}
	return problems, nil
}

func git(dir string, args ...string) (string, error) {
	cmd := exec.Command("git", args...)
	cmd.Dir = dir
	cmd.Stderr = os.Stderr
	out, err := cmd.Output()
	if err != nil {
		return "", fmt.Errorf("git %s: %w", strings.Join(args, " "), err)
	}
	return string(out), nil
}
