#!/usr/bin/env bash
# Runs the benchmarks in a Linux container and copies the results out.
# Usage: benchmarks/run.sh <label> [--quick] [--include <regex>]
# Set BENCHMARK_MACHINE to describe the hardware, which a container cannot see in full.
set -euo pipefail
cd "$(dirname "$0")/.."

usage() {
    echo "Usage: benchmarks/run.sh <label> [--quick] [--include <regex>]" >&2
    exit 1
}

label=${1:-}
[[ $label =~ ^[a-z0-9][a-z0-9-]*$ ]] || usage
shift
quick=false
include='.*'
while (($#)); do
    case $1 in
        --quick) quick=true; shift ;;
        --include) include=${2:?--include needs a regex}; shift 2 ;;
        *) usage ;;
    esac
done

# Quick numbers are not measurements, so they stay out of the committed results.
results=benchmarks/results
if $quick; then
    results=benchmarks/build/quick-results
fi
target=$results/$(date +%F)-$label
if [[ -e $target ]]; then
    echo "Results are never overwritten, choose another label: $target" >&2
    exit 1
fi

# Read before the build, so they describe the code that goes into the image.
commit=$(git rev-parse HEAD)
uncommitted=$(git status --porcelain --untracked-files=all -- \
    engine benchmarks ':(exclude)benchmarks/results')
docker build -f benchmarks/Dockerfile -t minibroker-benchmarks .

# /data is a new volume for every run, removed with the container.
container=$(docker create -v /data \
    -e BENCHMARK_GIT_COMMIT="$commit" \
    -e BENCHMARK_UNCOMMITTED_FILES="$uncommitted" \
    -e BENCHMARK_MACHINE="${BENCHMARK_MACHINE:-unknown}" \
    -e BENCHMARK_DOCKER_HOST="$(docker info --format '{{.OperatingSystem}}')" \
    minibroker-benchmarks "$label" "$include" "$quick" /results /data)
trap 'docker rm -fv "$container" > /dev/null' EXIT

docker start -a "$container"
mkdir -p "$results"
docker cp "$container:/results" "$target"
echo "Results stored in $target"
