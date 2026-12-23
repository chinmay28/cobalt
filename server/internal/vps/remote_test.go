package vps

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

// The scripts themselves, run by the shell into a directory standing in for
// the VPS, with stand-ins for what would change this machine.

const (
	oneKey     = "ssh-ed25519 AAAAone cobalt-tv@pi"
	anotherKey = "ssh-ed25519 AAAAtwo cobalt-tv@fire"
)

func shell(t *testing.T, root, name string, vars ...string) string {
	t.Helper()
	bin := filepath.Join(root, "bin")
	os.MkdirAll(bin, 0o755)
	stub := "#!/bin/sh\necho \"$(basename \"$0\") $*\" >> " + filepath.Join(root, "log") + "\n"
	for _, tool := range []string{"useradd", "usermod"} {
		os.WriteFile(filepath.Join(bin, tool), []byte(stub), 0o755)
	}
	// Knows a user once useradd has made one, whoever this machine really has.
	knows := "#!/bin/sh\ngrep -q \"^useradd .*$1\" " + filepath.Join(root, "log") + " 2>/dev/null\n"
	os.WriteFile(filepath.Join(bin, "id"), []byte(knows), 0o755)
	script, err := scripts.ReadFile("remote/" + name + ".sh")
	if err != nil {
		t.Fatal(err)
	}
	c := exec.Command("bash", "-c", takeIn[len("bash -c '"):len(takeIn)-1])
	c.Env = append(append(os.Environ(), "PATH="+bin+":"+os.Getenv("PATH"), "ROOT="+root, "HOME="+filepath.Join(root, "home")), vars...)
	c.Stdin = strings.NewReader(string(script))
	out, err := c.CombinedOutput()
	if err != nil {
		t.Fatalf("%s: %v\n%s", name, err, out)
	}
	return string(out)
}

func contents(t *testing.T, path string) string {
	t.Helper()
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return string(data)
}

func TestTheTunnelsUserMayOnlyCarryConnections(t *testing.T) {
	root := t.TempDir()
	keys := filepath.Join(root, "var/lib/cobalt-tunnel/.ssh/authorized_keys")
	for _, key := range []string{oneKey, anotherKey, oneKey} {
		if out := shell(t, root, "tunnel", "PUBLIC_KEY="+key); !strings.Contains(out, "user=cobalt-tunnel") {
			t.Fatalf("it said %q", out)
		}
	}
	// Each device's key once, and none may do anything else.
	want := `restrict,port-forwarding,command="/bin/false" `
	if got := contents(t, keys); got != want+anotherKey+"\n"+want+oneKey+"\n" {
		t.Fatalf("authorized_keys:\n%s", got)
	}
	log := contents(t, filepath.Join(root, "log"))
	if strings.Count(log, "useradd --system") != 1 || !strings.Contains(log, "usermod -p *") {
		t.Fatalf("ran:\n%s", log)
	}
}

func TestSealingTakesOutOurKeyAndNoOther(t *testing.T) {
	root := t.TempDir()
	keys := filepath.Join(root, "home/.ssh/authorized_keys")
	os.MkdirAll(filepath.Dir(keys), 0o700)
	os.WriteFile(keys, []byte("# mine\nssh-rsa AAAAmine me@laptop\n"+oneKey+"\n"), 0o600)
	for i := 0; i < 2; i++ {
		if out := shell(t, root, "seal", "PUBLIC_KEY="+oneKey); !strings.Contains(out, "sealed=yes") {
			t.Fatalf("it said %q", out)
		}
		if got := contents(t, keys); got != "# mine\nssh-rsa AAAAmine me@laptop\n" {
			t.Fatalf("authorized_keys:\n%s", got)
		}
	}
	if info, _ := os.Stat(keys); info.Mode().Perm() != 0o600 {
		t.Fatalf("its mode is now %v", info.Mode())
	}
	// Ours the only one, and none at all.
	os.WriteFile(keys, []byte(oneKey+"\n"), 0o600)
	shell(t, root, "seal", "PUBLIC_KEY="+oneKey)
	if got := contents(t, keys); got != "" {
		t.Fatalf("authorized_keys:\n%s", got)
	}
}

// quickstart is the installer's part, as install.sh relies on it.
const quickstart = `#!/bin/bash
echo "$COBALT_INSTALL $COBALT_BIND $COBALT_TIMEZONE $VERSION ${COBALT_BINARY##*/}" >> "$ROOT/installs"
mkdir -p "$ROOT/etc/cobalt" "$ROOT/usr/local/bin"
printf 'COBALT_PORT=9000\nCOBALT_PASSWORD=%s\n' "$COBALT_PASSWORD" > "$ROOT/etc/cobalt/cobalt.env"
printf '#!/bin/sh\necho v1.2.3\n' > "$ROOT/usr/local/bin/cobalt"
chmod +x "$ROOT/usr/local/bin/cobalt"
echo "[7/7] Is it running?"
`

func TestInstalling(t *testing.T) {
	root := t.TempDir()
	install := func(password, program string) string {
		dir := filepath.Join(root, "sent")
		os.MkdirAll(filepath.Join(dir, "scripts"), 0o755)
		os.WriteFile(filepath.Join(dir, "scripts/quickstart.sh"), []byte(quickstart), 0o755)
		if program != "" {
			os.WriteFile(filepath.Join(dir, "cobalt"), []byte(program), 0o755)
		}
		out := shell(t, root, "install", "DIR="+dir, "VERSION=v1.2.3", "NEW_PASSWORD="+password, "ZONE=Europe/London")
		if _, err := os.Stat(dir); !os.IsNotExist(err) {
			t.Errorf("what was sent is still there: %v", err)
		}
		return out
	}
	out := install("new one", "")
	for _, line := range []string{"port=9000", "password=new one", "installed=v1.2.3", "[7/7] Is it running?"} {
		if !strings.Contains(out, line+"\n") {
			t.Errorf("it did not say %q:\n%s", line, out)
		}
	}
	// Another device, or an upgrade: the password that is there stays.
	if out := install("another", "#!/bin/sh\n"); !strings.Contains(out, "password=new one\n") {
		t.Errorf("the password changed:\n%s", out)
	}
	install("another", "#!/bin/sh\nexit 126\n")
	// Built, unless a program was sent that runs there.
	want := "source 127.0.0.1 Europe/London v1.2.3 \nrelease 127.0.0.1 Europe/London v1.2.3 cobalt\nsource 127.0.0.1 Europe/London v1.2.3 \n"
	if got := contents(t, filepath.Join(root, "installs")); got != want {
		t.Errorf("installs:\n%s", got)
	}
}
