// Command fakevps is a pretend VPS for the browser tests: an SSH server on
// this machine that "installs" Cobalt TV by starting the binary it is given.
//
//	fakevps <cobalt binary> <data directory> <host:port>=<where that really is>…
//
// It prints {"port": …}, and authorizes for root each line for
// authorized_keys that it reads, saying "added". It ends with its input.
package main

import (
	"bufio"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"time"

	"github.com/chinmay28/cobalt/server/internal/vpsfake"
)

func main() {
	if len(os.Args) < 3 {
		log.Fatal("usage: fakevps <cobalt binary> <data directory> [host:port=address]…")
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		log.Fatal(err)
	}
	port := ln.Addr().(*net.TCPAddr).Port
	ln.Close()
	var cobalt *exec.Cmd
	o := vpsfake.Options{Port: port, Hosts: map[string]string{}, Pause: 150 * time.Millisecond}
	o.Install = func(password string) error {
		if cobalt != nil {
			return nil
		}
		cobalt = exec.Command(os.Args[1], "serve", "--bind", "127.0.0.1", "--port", strconv.Itoa(port), "--data", os.Args[2])
		cobalt.Env = append(os.Environ(), "COBALT_PASSWORD="+password)
		if err := cobalt.Start(); err != nil {
			return err
		}
		for i := 0; i < 100; i++ {
			if res, err := http.Get(fmt.Sprintf("http://127.0.0.1:%d/api/info", port)); err == nil {
				res.Body.Close()
				return nil
			}
			time.Sleep(50 * time.Millisecond)
		}
		return fmt.Errorf("it did not start")
	}
	for _, pair := range os.Args[3:] {
		name, address, _ := strings.Cut(pair, "=")
		o.Hosts[name] = address
	}
	v, err := vpsfake.Start(0, o)
	if err != nil {
		log.Fatal(err)
	}
	fmt.Printf("{\"port\": %d}\n", v.Addr.Port)
	in := bufio.NewScanner(os.Stdin)
	for in.Scan() {
		if err := v.Authorize("root", in.Text()); err != nil {
			fmt.Println(err)
			continue
		}
		fmt.Println("added")
	}
	if cobalt != nil {
		cobalt.Process.Kill()
		cobalt.Wait()
	}
}
