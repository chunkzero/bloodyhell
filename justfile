blood := env("BLOOD", "blood")

# Downloads the pinned inputs and writes the generated code. Needs Java for Mojang's data generator.
# The generator is its own workspace, because the main one doesn't check until its output exists.
gen:
    mkdir -p .cache/gen/mc
    cp -u gen/*.blood gen/package.lock .cache/gen/
    cp -u mc/*.blood .cache/gen/mc/
    cd .cache/gen && {{blood}} build gen.main -o ../bloodyhell-gen
    .cache/bloodyhell-gen

# Points a second worktree at this checkout's downloads.
share from:
    mkdir -p .cache
    for f in {{from}}/.cache/*; do case "$f" in */gen|*/bloodyhell-gen) ;; *) ln -sfn "$f" .cache/ ;; esac; done
