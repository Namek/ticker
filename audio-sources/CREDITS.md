# Recorded sounds

Moments' sounds are edits of real acoustic recordings. The source audio files are included here; the app bundles only the edited mono 44.1 kHz / 16-bit PCM WAVs and does not download audio. All 15 sounds are verified **CC0 1.0 / public domain** with no attribution requirement.

| App sound | Original recording | Creator | License |
| --- | --- | --- | --- |
| Clock tick | [Grandfather clock, ticking](https://bigsoundbank.com/grandfather-clock-ticking-s1567.html), `clock-original.wav` | Joseph SARDIN | CC0 1.0 / public domain |
| Electric wall clock | [clock-tick-01.flac](https://freesound.org/people/pbimal/sounds/534094/), `electric-clock-original.mp3` | pbimal | CC0 1.0 / public domain |
| Wooden temple block | [Ashboy34 - Temple block - (wooden room)](https://freesound.org/people/Sadiquecat/sounds/742277/), `temple-block-original.mp3` | Sadiquecat, based on a recording by ashboy34 | CC0 1.0 / public domain |
| Wood block | [Block "Meinl" in wood](https://bigsoundbank.com/block-meinl-in-wood-s0466.html), `wood-block-original.wav` | Joseph SARDIN | CC0 1.0 / public domain |
| Water drop | [Water_drop_9.wav](https://freesound.org/people/deleted_user_2104797/sounds/166325/), `water-drop-original.mp3` | deleted_user_2104797 | CC0 1.0 / public domain |
| Soft drum | [Frame drum_oneshot_RAW_13.wav](https://freesound.org/people/cabled_mess/sounds/345636/), `soft-drum-original.mp3` | cabled_mess | CC0 1.0 / public domain |
| Kalimba | [Mbira, note #2](https://bigsoundbank.com/mbira-note-2-s2286.html), `kalimba-original.wav` | Joseph SARDIN | CC0 1.0 / public domain |
| Triangle | [Triangle muffled #1](https://bigsoundbank.com/triangle-muffled-1-s1690.html), `triangle-original.wav` | Joseph SARDIN | CC0 1.0 / public domain |
| Tongue drum | [F3 - steel tongue drum](https://freesound.org/people/hollandm/sounds/692829/), `tongue-drum-original.mp3` | hollandm | CC0 1.0 / public domain |
| Chime | [ChaliceChime.wav](https://freesound.org/people/ChaliceAV/sounds/509926/), `chime-original.mp3` | ChaliceAV | CC0 1.0 / public domain |
| Soft bell | [Bright Tibetan Bell Ding B Note - cleaner](https://freesound.org/people/steaq/sounds/346328/), `bell-original.mp3` | steaq | CC0 1.0 / public domain |
| Low bell | [bec low bell solo.wav](https://freesound.org/people/HMTSCCSound/sounds/554655/), `low-bell-original.mp3` | HMTSCCSound | CC0 1.0 / public domain |
| Tingsha cymbals | [Tingsha Cymbal](https://freesound.org/people/steffcaffrey/sounds/435074/), `tingsha-original.mp3` | steffcaffrey | CC0 1.0 / public domain |
| Singing bowl | [Tibetan Bowl Struck #1](https://bigsoundbank.com/tibetan-bowl-struck-s1110.html), `bowl-original.wav` | Joseph SARDIN | CC0 1.0 / public domain |
| Gong | [gong hit soft close .wav](https://freesound.org/people/thma/sounds/245876/), `gong-original.mp3` | thma | CC0 1.0 / public domain |

BigSoundBank and Freesound identify all selected recordings as CC0: [CC0 1.0 legal text](https://creativecommons.org/publicdomain/zero/1.0/legalcode). BigSoundBank sources are lossless WAVs. Freesound sources are public high-quality MP3 previews because original uploads require a Freesound login.

License statements for the retained recordings (`clock-original.wav`, `gong-original.mp3`, `low-bell-original.mp3`, `temple-block-original.mp3`, `tingsha-original.mp3`) were checked on 2026-10-05 and 2026-10-15. The Wooden temple block source is Sadiquecat's edit of [ashboy34's wooden-block recording](https://freesound.org/people/ashboy34/sounds/544881/). License statements for the upgraded and newly added recordings were verified directly on their Freesound and BigSoundBank pages on 2026-12-19.

Original download URLs:

- Clock tick: <https://bigsoundbank.com/UPLOAD/bwf-en/1567.wav>
- Electric wall clock: <https://cdn.freesound.org/previews/534/534094_11830391-hq.mp3>
- Wooden temple block: <https://cdn.freesound.org/previews/742/742277_5287430-hq.mp3>
- Wood block: <https://bigsoundbank.com/UPLOAD/bwf-en/0466.wav>
- Water drop: <https://cdn.freesound.org/previews/166/166325_2104797-hq.mp3>
- Soft drum: <https://cdn.freesound.org/previews/345/345636_5450487-hq.mp3>
- Kalimba: <https://bigsoundbank.com/UPLOAD/bwf-en/2286.wav>
- Triangle: <https://bigsoundbank.com/UPLOAD/bwf-en/1690.wav>
- Tongue drum: <https://cdn.freesound.org/previews/692/692829_5309408-hq.mp3>
- Chime: <https://cdn.freesound.org/previews/509/509926_11144818-hq.mp3>
- Soft bell: <https://cdn.freesound.org/previews/346/346328_1474204-hq.mp3>
- Low bell: <https://cdn.freesound.org/previews/554/554655_7990256-hq.mp3>
- Tingsha cymbals: <https://cdn.freesound.org/previews/435/435074_1844073-hq.mp3>
- Singing bowl: <https://bigsoundbank.com/UPLOAD/bwf-en/1110.wav>
- Gong: <https://cdn.freesound.org/previews/245/245876_40734-hq.mp3>

## Mastering and loudness matching

Run `python3 scripts/prepare_sounds.py` with FFmpeg installed to reproduce all bundled WAVs. Ordinary Android builds use the checked-in WAVs and do not require FFmpeg.

The 2026-12-19 rework upgrades the three weakest previous sources (`electric_clock`, `bowl`, `bell`) with cleaner CC0 recordings, fixes stereo-to-mono comb filtering on `tingsha` by using the left channel, adds seven new acoustic instruments (`wood_block`, `water_drop`, `soft_drum`, `kalimba`, `triangle`, `tongue_drum`, `chime`), and applies consistent mastering across all 15 sounds:

- Converts to mono 44.1 kHz / 16-bit PCM WAV, removes DC offset, and trims to a single clean strike starting within the first 15 ms.
- Uses targeted high-pass filtering and subtle tonal EQ to clear low-end rumble, reveal upper-harmonic clarity on phone speakers (`tick`, `soft_drum`, `tongue_drum`, `low_bell`, `gong`), and tame harsh high-frequency peaks (`bell`, `triangle`, `tingsha`).
- Matches perceived loudness across the set: sustained cues use ITU-R BS.1770 max momentary loudness (`-16.5 LUFS`, with `tingsha` gently tucked to `-17.5 LUFS`, `soft_drum` lifted with warm upper-harmonic body to `-15.4 LUFS`, `gong` lifted with bronze harmonic presence and natural exponential decay to `-13.8 LUFS`, and `tongue_drum` lifted with harmonic presence to `-12.5 LUFS` so low-fundamental sounds stay evenly audible on small phone speakers), and short percussive cues use peak 100 ms K-weighted RMS (`-16.7` to `-15.5 dBFS`).
- Applies a smooth 1.5 ms attack fade, cosine-power tail fades, and a transparent soft-knee limiter with a strict `-1.0 dBTP` true-peak ceiling so no sample clips on device DACs or when overlapping three tails at 1–2 second intervals (all worst-case 3-stream sums remain below `0.95` full scale).
- Every sample stays well under SoundPool's 1 MB decoded limit.
