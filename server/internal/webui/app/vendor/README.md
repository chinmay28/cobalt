# Other people's code

Three libraries, each as its authors published it on npm, kept here so that
nothing is fetched from anywhere when the page runs and nothing has to be built
before it does. Each is under the licence beside it.

| File | What | Version | Licence |
|---|---|---|---|
| `hls.min.js` | [hls.js](https://github.com/video-dev/hls.js): plays HLS through Media Source Extensions | 1.5.20 (`dist/hls.min.js`) | Apache-2.0 (`hls.LICENSE`) |
| `mpegts.js` | [mpegts.js](https://github.com/xqq/mpegts.js): repackages an MPEG-TS stream for the browser as it arrives | 1.8.0 (`dist/mpegts.js`) | Apache-2.0 (`mpegts.LICENSE`) |
| `htm-preact.js` | [htm](https://github.com/developit/htm) with [Preact](https://preactjs.com) inside: the page's views | htm 3.1.1 (`preact/standalone.module.js`) | Apache-2.0 (`htm.LICENSE`), MIT (`preact.LICENSE`) |

The only change to any of them: the last line of the first two, which pointed
at a source map that is not shipped, is removed.

To take a newer one: `npm pack <name>@<version>`, copy the file named above
out of the tarball, drop its `sourceMappingURL` line, and update this table.
