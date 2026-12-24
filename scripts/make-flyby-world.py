#!/usr/bin/env python3
"""Recreate the fixed-seed SupernovaFlyby world: a level.dat only, so terrain generates fresh.

Usage: make-flyby-world.py <saves dir> [seed]
"""
import glob
import gzip
import os
import shutil
import struct
import sys

WORLD = "SupernovaFlyby"
# Jungle everywhere within 96 blocks of 0,0.
JUNGLE_SEED = 731
TAG_END, TAG_BYTE, TAG_INT, TAG_LONG, TAG_STRING, TAG_COMPOUND = 0, 1, 3, 4, 8, 10


def world_data(seed):
    return [
        ("version", TAG_INT, 19133),
        ("LevelName", TAG_STRING, WORLD),
        ("RandomSeed", TAG_LONG, seed),
        ("generatorName", TAG_STRING, "default"),
        # Without it WorldInfo reads version 0 and turns "default" into default_1_1, which has no jungle.
        ("generatorVersion", TAG_INT, 1),
        ("GameType", TAG_INT, 1),
        ("MapFeatures", TAG_BYTE, 1),
        ("allowCommands", TAG_BYTE, 1),
        ("initialized", TAG_BYTE, 0),
    ]


def string(value):
    raw = value.encode("utf-8")
    return struct.pack(">H", len(raw)) + raw


def payload(tag, value):
    if tag == TAG_BYTE:
        return struct.pack(">b", value)
    if tag == TAG_INT:
        return struct.pack(">i", value)
    if tag == TAG_LONG:
        return struct.pack(">q", value)
    if tag == TAG_STRING:
        return string(value)
    return b"".join(named(n, t, v) for n, t, v in value) + bytes([TAG_END])


def named(name, tag, value):
    return bytes([tag]) + string(name) + payload(tag, value)


def main(argv):
    if len(argv) not in (2, 3):
        sys.exit("usage: make-flyby-world.py <saves dir> [seed]")
    seed = int(argv[2]) if len(argv) == 3 else JUNGLE_SEED
    saves = os.path.abspath(argv[1])
    target = os.path.join(saves, WORLD)
    if os.path.islink(target) or os.path.basename(os.path.realpath(target)) != WORLD:
        sys.exit("error: refusing to replace " + target)

    if os.path.isdir(target):
        shutil.rmtree(target)
    for backup in glob.glob(os.path.join(glob.escape(saves), WORLD + "-*.zip")):
        if os.path.isfile(backup):
            os.remove(backup)

    os.makedirs(target)
    with gzip.open(os.path.join(target, "level.dat"), "wb") as out:
        out.write(named("", TAG_COMPOUND, [("Data", TAG_COMPOUND, world_data(seed))]))
    print("created " + target)


if __name__ == "__main__":
    main(sys.argv)
