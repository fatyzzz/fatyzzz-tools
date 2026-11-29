#!/bin/sh
# Builds ./harness: the native Beats+ render (../engine.cpp, ../beats.h) with mocked host functions, offline.
set -e
cd "$(dirname "$0")"
clang++ -std=c++17 -O2 -arch arm64 -fno-exceptions -fno-rtti -I../third_party -framework Accelerate -o harness harness.cpp
echo "HARNESS_OK $(pwd)/harness"
