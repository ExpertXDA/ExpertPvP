# Fabric replay capture

`ClientCaptureAdapter` owns live Minecraft references on the client thread.
The recorder receives immutable events and copied data. Disabling capture
unregisters the adapter and releases its live references.

Capture observes loaded client sections within recorded bounds. A missing section
inside those bounds is unknown. Unloads or replacements end a section lifetime.
Block hooks delegate the original write once and record the before and after
states of admitted commits. Auxiliary light and biome data update separately.

Each entity has a recording-local track and lifetime. Position, pose, animation
and selected equipment fields are recorded when available. The capture excludes
inventory contents, arbitrary NBT and skin downloads. Teleports and corrections
mark a boundary in the sampled movement.
