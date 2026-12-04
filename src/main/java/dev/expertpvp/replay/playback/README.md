# Replay state reconstruction

`SceneMaterializer` applies events in order. Chunk incarnations and entity track
generations distinguish replacements from updates. Unknown cells and known air
are separate states. A gap invalidates the affected data. A later baseline can
restore coverage from its own timestamp.

`SeekEngine` loads a checkpoint and streams events into a private candidate.
Only the current seek generation can publish its result. The caller owns the
reader and its leases. A checkpoint that references newly built section pages
must be written after those pages.

Interpolation uses recorded spatial fields. Teleports, gaps, epoch changes and
track lifetimes break interpolation. Equipment, poses and other discrete changes
apply at their event timestamps.
