#!/bin/sh
# Build the macOS arm64 engine library (ad-hoc signed) into ../package/libfatyzzz_engine.dylib, which tools/build.sh
# ships with the mod. The shipped dylib is universal: if it is, only its arm64 slice is replaced, so the prebuilt
# Intel (x86_64) slice stays. Run this before tools/build.sh fatyzzz-engine. Needs the Xcode command line tools.
set -e
cd "$(dirname "$0")"
mkdir -p ../package
clang++ -std=c++17 -O2 -Wall -Wextra -arch arm64 -dynamiclib -fno-exceptions -fno-rtti -DFATYZZZ_STAGE=${STAGE:-6} -Ithird_party -framework Accelerate \
  -o libfatyzzz_engine.dylib engine.cpp
D=../package/libfatyzzz_engine.dylib
if [ -f "$D" ] && lipo -archs "$D" | grep -q x86_64; then
  lipo "$D" -replace arm64 libfatyzzz_engine.dylib -output libfatyzzz_engine.dylib
fi
codesign -f -s - libfatyzzz_engine.dylib
mv libfatyzzz_engine.dylib "$D"
echo "NATIVE_OK $(cd ../package && pwd)/libfatyzzz_engine.dylib ($(lipo -archs "$D"))"
