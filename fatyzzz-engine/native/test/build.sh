#!/bin/sh
# Builds ./fbh: the F-Beats render (../fbeats.h, ../fbeats_rev.h) offline, wav -> blocks -> wav (see fbh.cpp).
set -e
cd "$(dirname "$0")"
clang++ -std=c++17 -O2 -arch arm64 -fno-exceptions -fno-rtti -framework Accelerate -o fbh fbh.cpp
echo "HARNESS_OK $(pwd)/fbh"
