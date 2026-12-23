# The Cobalt TV server: one Go binary with the web app inside it.
#
#   make          build ./cobalt for this machine
#   make test     Go tests (with the race detector) and the web app's unit tests
#   make e2e      the app in a real browser, against the server's demo portal
#   make dist     release binaries for a Raspberry Pi (and a PC), with checksums
#   make run      build and serve the demo on http://localhost:8027
#
# The version is worked out by ../scripts/version.sh, the same as the APK's.

VERSION ?= $(shell ../scripts/version.sh 2>/dev/null || echo dev)
PKG     := github.com/chinmay28/cobalt/server
LDFLAGS := -s -w -X $(PKG)/internal/version.Version=$(VERSION)
GOFLAGS := -trimpath

# What a Raspberry Pi runs: arm64 on a 3, 4, 5 or Zero 2 with the 64-bit OS;
# armv6 on anything with the 32-bit OS, the first Pi and the Zero included.
PLATFORMS := linux-arm64 linux-armv6 linux-amd64

.PHONY: build test test-go test-js e2e dist run check clean

build:
	CGO_ENABLED=0 go build $(GOFLAGS) -ldflags '$(LDFLAGS)' -o cobalt ./cmd/cobalt

test: test-go test-js

test-go:
	test -z "$$(gofmt -l .)" || { gofmt -l .; echo "gofmt: the files above need formatting" >&2; exit 1; }
	go vet ./...
	go test -race -count=1 ./...

test-js:
	cd internal/webui && node --test "test/*.test.js"

# Needs Playwright where node can find it (cd e2e && npm install, then
# npx playwright install chromium), and a browser that decodes H.264 and AAC:
# COBALT_E2E_CHANNEL=chrome uses an installed Chrome in place of Playwright's.
e2e: build
	go build -o fakevps ./cmd/fakevps
	cd e2e && COBALT_BIN=$(CURDIR)/cobalt FAKEVPS_BIN=$(CURDIR)/fakevps node --test --test-concurrency=1 "*.test.mjs"

check: test e2e

dist:
	rm -rf dist && mkdir -p dist
	CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build $(GOFLAGS) -ldflags '$(LDFLAGS)' -o dist/cobalt-linux-arm64 ./cmd/cobalt
	CGO_ENABLED=0 GOOS=linux GOARCH=arm GOARM=6 go build $(GOFLAGS) -ldflags '$(LDFLAGS)' -o dist/cobalt-linux-armv6 ./cmd/cobalt
	CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build $(GOFLAGS) -ldflags '$(LDFLAGS)' -o dist/cobalt-linux-amd64 ./cmd/cobalt
	cd dist && sha256sum $(addprefix cobalt-,$(PLATFORMS)) > SHA256SUMS

run: build
	./cobalt serve --demo

clean:
	rm -rf cobalt fakevps dist
