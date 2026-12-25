# Dive

A 50-second, 1920x1080, 24 fps film made only from code. One continuous move:
eye -> black hole -> Earth -> hurricane -> ocean -> the same eye.

No camera, footage, image generator or stock audio. The only outside inputs are
two public geographic tables: Natural Earth coastlines (`world-atlas`) and a
city/population list (`all-the-cities`). They place the land and the night lights.

## Clock

72 BPM at 24 fps: one beat is 20 frames, one bar is 80, and 15 bars are exactly 50 s.
Every passage from one world to the next is on a bar line.

| Bar | Frame | Time | Event |
|---|---|---|---|
| 1 | 0 | 0.00 s | the eye |
| 3 | 160 | 6.67 s | through the pupil, to the black hole |
| 6 | 400 | 16.67 s | past the horizon, to Earth |
| 9 | 640 | 26.67 s | into the eye of the hurricane |
| 11 | 800 | 33.33 s | through the sea surface |
| 14 | 1040 | 43.33 s | out through the pupil |

## No cuts

The worlds are nested. Each one is already being rendered inside the opening of the
one before it: the black hole inside the pupil, Earth inside the black hole's shadow,
and the deep sea inside the pupil on the way out. Orbit to sea floor is one
renderer with one camera path (`storm.ispc`, `march.py`).

## Files

- `eye.py`, `iris_bake.py`: eye geometry, textures, light bake, Cycles (`bpy`) render
- `bh.ispc`, `sky.isph`: Schwarzschild light paths, volumetric disk, stars
- `planet.ispc`, `planet_bake.py`, `geo.js`: Earth maps
- `storm.ispc`: atmosphere, volumetric hurricane, sea surface
- `deep.isph`: underwater light, bubbles, whales, plankton
- `score.py`: music and sound design
- `cam.py`, `march.py`, `film.py`: timing, camera paths, compositing, grade, encode

## Build

Needs `ispc`, `gcc`, `ffmpeg`, node, and Python 3.13 with
`bpy numpy scipy opencv-python-headless OpenEXR`. The kernels are compiled for AVX-512;
change `--target` in `isp.py` for other CPUs.

```sh
export FILM_WORK=/some/scratch/dir
# geo.js: npm pack world-atlas all-the-cities, extract beside it, install topojson-client and pbf@3
python iris_bake.py $FILM_WORK/iris.npz
python planet_bake.py <dir with land.json and cities.json>
python eye.py bake
python film.py world 60 1092
SPP=7 python film.py eye 0 1200
python score.py $FILM_WORK/score.wav .74
python film.py encode 0 1200 1 dive.mp4 $FILM_WORK/score.wav
```
