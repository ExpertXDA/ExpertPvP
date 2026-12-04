# Replay viewport

The viewport renders into its own color and depth target. It receives scene
geometry and a camera from the replay screen. The GUI displays the resulting
texture. `ReplayScreen.demo(parent)` uses a fixed synthetic scene to exercise
perspective, lighting, depth testing and animation.

Closing or resizing the viewport detaches its GPU resources. The renderer waits
until queued GUI draws have sampled their textures, then uses a GPU fence before
releasing them. The 96 MiB GPU budget covers active and retired allocations.

The demo closes when its live context changes or resources are reloaded. Camera
controls affect only the replay viewport.
