# Multi-note memory: local storage foundation

This phase adds a dormant, application-private, no-backup v2 store for Memory
Probe. No screen, session transport, automatic write, real account migration, or
action execution is connected. The existing single card is unchanged.

A store is scoped to a verified account and a local space. It separates notes
(title, text, tags) and tasks (objective, progress, next step, status) and supports
private search, pinning, archival, a single active task per space, and bounded
recall selection. Manual edits are possible while paused; recall is disabled.
The next step is inert descriptive text, never a command. Limits are 50 notes,
30 tasks, 2,048 UTF-8 bytes per note body, and 128 KiB serialized per space.
Rejected changes do not evict existing entries.

Migration imports the exact legacy card and mode into General and verifies the
new file after atomic replacement. It keeps legacy bytes intact. Existing v2
always wins; a corrupt v2 never falls back. Clear and disable write an empty
v2 marker so that importing again cannot restore cleared entries. No fallback
is automatic. Before enabling or integrating v2, the caller must offer the
legacy migration first and must stop using v1 as the live store after migration.
The integration must decide when to delete retained v1 bytes, coordinate
sign-out and both versions' deletion, and define a bounded space lifecycle.
This foundation does not itself make a whole-account erasure or retention policy.

Updates use a process-local lock and a checked epoch/revision; simultaneous
external-process writers are not supported. Before shipping any Joy integration,
add an explicit scope-safe disclosure/selection UI and keep recalled text separate
from actions; no API calls or credentials are added by this phase.

An eventual automatic-write API must enforce ENABLED and the current scope and
epoch atomically within the mutation, not via a separate state read. The present
put methods are for manual edits and must not be called by capture code. Recall
returns records, not a transport payload: a future sender must separately
limit serialized UTF-8 bytes, disclose what will leave the device, and must not
resume the legacy reader if v2 starts failing.

The Memory Library preview now exposes General from the idle menu of the exact
Memory Probe package only. It requests explicit library opt-in, copies a valid
existing card once, and clearly distinguishes local library edits from the
original card still used by Joy. General is the sole accessible v2 space; its
data and temporary writes are removed for the verified outgoing account on
explicit account change or sign-out. Both original and synthetic memories still
follow their existing sign-out cleanup. Clear library affects only v2, retaining
its empty marker and leaving the original card intact. No session is wired to v2.

Every dialog rechecks the idle session state and account scope before reading
or changing the library. Account cleanup records a scoped pending marker until
both memory versions are cleared; a failed cleanup blocks library access for that
account while the marker remains. A failed marker write blocks access in the
current process; persistent recovery cannot be guaranteed if storage itself is
unwritable. Sign-out still clears the login even if local cleanup reports failure.
