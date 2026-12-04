# Duel notification presets

Original procedural recipes rendered through ExpertSound 0.30.1. No input samples.
The recipes and sounds are covered by the [ExpertPvP license](../LICENSE).
ExpertSound's renderer is an external authoring tool and is not bundled.

- [Soft double ping](recipes/soft_ping.json)
- [Glass shimmer](recipes/glass_call.json)
- [Rising ready signal](recipes/ready_sweep.json)
- [Low pulse](recipes/low_pulse.json)
- [Arena strike](recipes/arena_strike.json)
- [Battle drums](recipes/battle_drum.json)
- [Energy surge](recipes/energy_surge.json)
- [Battle opening](recipes/round_fanfare.json)

Run `python tools/generate_duel_sounds.py --skill-dir <ExpertSound skill directory>` to rebuild the presets. Use `--group combat` for the four combat sounds. The renderer is only needed when rebuilding the Ogg files.
