# Todo

- [ ] Weighted blended order-independent transparency for the translucent cloud faces (needed, but later), as on
  `origin/main`: RGBA32F accumulation target, depth copy, composite pass. The plain unsorted alpha blending used now
  does not depend on the order because all clouds have one colour, but the 8-bit framebuffer may band the faintest
  edges.
