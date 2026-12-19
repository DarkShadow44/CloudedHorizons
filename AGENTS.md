# Agent Instructions

1. Do not access the web or make network requests for any reason.
2. Do not stage files in Git unless the user explicitly requests it.
3. Do not compile or build this Minecraft project unless the user explicitly requests it.
4. `Architecture.md` is the high-level overview of the whole architecture. Read it first, and keep it up to date: any
   change that adds, removes or reshapes a part it describes updates it in the same change.

## Project Environment

- Clouded Horizons runs with Angelica, LWJGL3ify, and modern OpenGL. Keep rendering code and mixins compatible with that environment.
