These Wayland protocol XML build inputs come from `wayland-protocols-misc` 0.3.12 (input-method-v2 and virtual-keyboard-v1) and `wayland-protocols` 0.32.13 (fractional-scale and viewporter). Copyright and permissive licenses are embedded in each protocol file. Generate headers and private C glue with the system wayland-scanner. No Cargo-cache or MyWM checkout dependency is required for generation.

The input-method XML has one prose-line trailing-space cleanup (upstream SHA256 33ac1a0325dcfefd566773928917b0251f54078d0f530852cbfe82aa0270a0d9); protocol definitions are unchanged.
