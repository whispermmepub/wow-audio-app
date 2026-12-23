# Nara Mini v1 Burmese frontend assets

This directory contains the Nara Mini v1 Burmese frontend's upstream `lexicon_exceptions.tsv` and `mined_rules.tsv`, together with the Apache License 2.0 and applicable attribution notice. Nara Mini v1 is by Nara contributors, https://naraaudio.app; upstream project: https://huggingface.co/YeeNyunn/nara-mini-v1. Copyright 2026 Nara contributors. Licensed under the Apache License, Version 2.0; see `LICENSE` and `NOTICE`.

The Java implementation at `app/src/main/java/com/whisper/wowreader/NaraMyanmarFrontend.java` is a modified port of the upstream frontend. Upstream files consulted: `frontend/g2p_my.py`, `frontend/char_map.py`, `frontend/my_numbers.py`, `frontend/nara_names.py`, `frontend/nara_frontend.py`, `frontend/lexicon_exceptions.tsv`, and `frontend/mined_rules.tsv`. The Java source file carries its own modification and attribution notice. The two TSV resources are preserved verbatim from upstream.

Use the `AssetLoader` interface to open the two TSV files from app assets. This frontend covers Myanmar normalization, number verbalization, the bundled name dictionary, Burmese G2P, and Nara voice-vocabulary symbol mapping. It intentionally does not implement English phonemization.
