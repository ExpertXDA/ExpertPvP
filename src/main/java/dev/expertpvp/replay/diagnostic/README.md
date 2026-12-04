# Recorded scene diagnostics

The diagnostic screen takes a materialized recording and draws a 14 × 14 × 8
region around a supplied point. The caller owns the reader lease. The screen
uses a separate camera and the shared replay viewport.

It draws baked block geometry with flat colors and uses simplified entity rigs.
Unknown cells inside the capture bounds, positions outside those bounds and
known air are shown separately when the recording provides the bounds.
