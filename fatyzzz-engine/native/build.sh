#!/bin/sh
# Build libfatyzzz_engine.dylib (macOS arm64, ad-hoc signed) into ../package/, which tools/build.sh ships with the mod.
# Run this before tools/build.sh fatyzzz-engine. Needs the Xcode command line tools.
set -e
cd "$(dirname "$0")"
mkdir -p ../package
clang++ -std=c++17 -O2 -Wall -Wextra -arch arm64 -dynamiclib -fno-exceptions -fno-rtti -DFATYZZZ_STAGE=${STAGE:-6} -Ithird_party -framework Accelerate \
  -o libfatyzzz_engine.dylib engine.cpp
codesign -f -s - libfatyzzz_engine.dylib
mv libfatyzzz_engine.dylib ../package/
echo "NATIVE_OK $(cd ../package && pwd)/libfatyzzz_engine.dylib"
