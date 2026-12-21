// Package version is what this build calls itself.
package version

// Version is vYEAR.MONTH.PATCH, the scheme the Android app's releases use,
// worked out by scripts/version.sh and stamped in by the build
// (-ldflags "-X …/internal/version.Version=v2026.12.34"). A build nobody
// stamped is "dev".
var Version = "dev"
