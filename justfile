blood := env("BLOOD", "blood")

# Downloads the pinned inputs and writes the generated code. Needs Java for Mojang's data generator.
# The generator is its own workspace, because the main one doesn't check until its output exists.
gen:
    mkdir -p .cache/gen/mc
    cp -u tools/gen/*.blood tools/gen/package.lock .cache/gen/
    cp -u pkg/mc/*.blood .cache/gen/mc/
    cd .cache/gen && {{blood}} pkg fetch && {{blood}} build gen.main -o ../bloodyhell-gen
    .cache/bloodyhell-gen

# Points a second worktree at this checkout's downloads. Servers built here stay apart, or worktrees would run each other's.
share from:
    mkdir -p .cache
    for f in {{from}}/.cache/*; do case "$f" in */gen|*/copy|*/dev|*/bloodyhell-*) ;; *) ln -sfn "$f" .cache/ ;; esac; done

# Runs a game and reloads it when a file changes: `just dev room`
dev game:
    {{blood}} build bloodyhell_dev.main --dev --export-rt -o .cache/bloodyhell-dev
    .cache/bloodyhell-dev {{game}}
