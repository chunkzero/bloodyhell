# Java packet checks

Checks `java.wire` against vanilla. `run.sh` builds the program in `.cache/java-wire-test`; the last two commands need
what [the test peer](../java/README.md) needs.

```sh
test/java-wire/run.sh check 200                              # damaged copies per sample
test/java-wire/run.sh | test/java/run.sh decode              # every line should be ok or ok-reordered
test/java-wire/run.sh serve 25599 > sent.txt                 # then join with the bot
```

- `samples` (the default) prints at least one value of every packet, and every variant of every union, as
  `<state> <direction> <hex>`.
- `check` reads each sample and expects the same bytes back. Then it feeds the readers truncated and damaged samples
  and stacks nested too deep. A trap ends the program, so it fails when a reader has one.
- `serve` lets one player into a small world on 127.0.0.1, prints every packet the client sent, and expects our
  readers and writers to give the same bytes back.

`check` and `serve` name packets that came back different on stderr and exit with 1. A new packet, or a new variant,
needs a sample in `play_server.blood`, `play_client.blood`, `samples.blood` (other states) or `shared.blood` (unions).
