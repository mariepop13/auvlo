# Multi-note memory and selected session context

The Memory Library uses an application-private, no-backup v2 store in the
Auvlo and Auvlo Memory Preview builds. Sharing the original task card requires a reviewed choice on Home.
Widget and Quick Settings starts skip saved memory by default. Both use the same
account-specific choice in Settings → Quick access → Shortcut sessions.
Explicitly saving automatic memory with or without phone controls lets future
shortcut starts use a fresh automatic selection without displaying Start.
They never reuse handpicked items or the original card. Android sharing prompts
still apply. Phone controls with memory require a matching receipt.
Changing memory permissions or pausing the library invalidates this automatic
choice and routes shortcuts back to Start until a new preference is saved.
An absent shortcut field means the original no-memory behavior. Older test
builds with strict readers may reject the new optional field. Use a forward
update to retain the library.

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
v2 marker so that importing again cannot restore cleared entries. No automatic fallback occurs when an explicitly selected v2 context is
stale or unavailable. The ordinary v1 path is separate.

Updates use a process-local lock and a checked epoch/revision; simultaneous
external-process writers are not supported. Manual edits can change v2 content. With automatic memory enabled, Auvie may
add bounded candidates. The manually selected transport does not request
annotations or save anything Auvie says or does.

Open General from the Library while Auvlo or Memory Preview is idle. It requests explicit library opt-in, copies a valid
existing card once, and clearly distinguishes local library edits from the
original card still used by Auvie. General is the sole accessible v2 space; its
data and temporary writes are removed for the verified outgoing account on
explicit account change or sign-out. Both original and synthetic memories still
follow their existing sign-out cleanup. Clear library affects only v2, retaining
its empty marker and leaving the original card intact.

Every dialog rechecks the idle session state and account scope before reading
or changing the library. Account cleanup records a scoped pending marker until
both memory versions are cleared; a failed cleanup blocks library access for that
account while the marker remains. A failed marker write blocks access in the
current process; persistent recovery cannot be guaranteed if storage itself is
unwritable. Sign-out still clears the login even if local cleanup reports failure.

## Review before starting from Home

In both builds, Start opens the session review. Open **Settings → Memory & tasks** from Home to manage library permissions, limits and local data. Library opens directly to Notes and Tasks. Back from the library root returns to the main screen without opening a session review. Automatic shows the exact scoped excerpts
and task permissions. Choose items opens a read-only picker for one session.
Without memory skips all library entries, the original card and test data.
The separate original card or developer sample appears only when applicable.
Every mode needs a final start action. A changed selection is rejected before
launch. The app does not persist the review across activity recreation.

Library has All, Pinned and Archived filters. Archive suggestions appear
only when there are candidates. Settings separates automatic recall, task
editing, session limits, and destructive local data actions.

## Use in one Auvie voice session

Choose up to two notes and two open tasks (at most one ACTIVE), review the
exact offered excerpts, and explicitly start the selected voice session.
Only these excerpts leave the device, via Auvie's existing typed input channel.
Notes have at most 320 UTF-8 bytes of excerpt fields, tasks at most 400, and the
complete structured selection at most 2,048 UTF-8 bytes. Tags, IDs, account,
and all unselected library content are excluded. This is untrusted historical
reference, not permission for Auvie to act. No new API or credentials are used.

The selection is held in process memory and bound to General, the current
account, and the exact store epoch/revision and entry IDs. The screen-share
start carries only a short-lived single-use nonce and selection marker, not
note text. Editing, pausing, clearing, signing out, or replacing the selection
invalidates the attempt. The service checks again before it queues the attempt,
when the bridge consumes it, and under a store/transport lock at the final
nonblocking local data-channel enqueue. Stop cancels anything that has not
reached that enqueue; it cannot withdraw data already sent. The selection is
never retried on reconnect, process recreation, a missing receipt, or failure.
An invalid selected attempt does not send the old v1 card. The existing
control lock requires both a matching receipt and explicit approval. Check
**Enable device controls for this session** in Start or enable controls later
from the session menu. Approval resets on each review. Unlocking clears
earlier images and cancels pending input. Locked gestures report
`device_controls_locked` separately from `stale_context`. Failure leaves controls locked; end the session and
review a fresh selection rather than retrying it in place.

## Full access and individual permissions

In **Settings → Memory & tasks**, **Give Auvie full access** asks once before enabling automatic
memory, reading manual tasks, editing tasks saved by Auvie and editing manual
tasks. **Customize access** lets you change each permission independently,
subject to the dependencies below. Cancel leaves all settings unchanged.
The library must be active. Expanded limits require their own consent.
Manual notes stay out of automatic context. Read-only tasks stay protected
and pinned tasks cannot be archived. Auvie cannot delete tasks.

## Automatic memory

Automatic memory is off by default. A single separate opt-in covers local
Auvie-saved entries and the bounded startup recap of eligible Auvie-saved entries.
Activate it from Home or a separately authorized shortcut. Reconnecting does not resubmit the recap. Manual selected context wins for that session and has no writeback.
Start without memory skips both library and legacy memory. A no-memory session uses the ordinary non-memory device-action protections.

The existing typed channel sends setup and, when applicable, a bounded recap
under the exact account/library epoch guard. The phone only accepts a small
versioned annotation from a matching live session/window after the setup
receipt. Acceptance alone cannot unlock device actions. Standard automatic memory allows
at most four attempted candidates per session, at least four seconds apart, and does not
retry after Stop, return to the network, invalidation, or a missing receipt.
No raw transcript, camera content, or new API is requested or stored by this
feature. The annotation is not painted as raw text over the user's apps.

Auvie is instructed to use only facts and tasks the user clearly states in the
current session. The app cannot independently prove a spoken user turn or
guarantee that a candidate is accurate or free of sensitive information, so
review the Auvie-saved entries in the library and exclude or remove any that are
wrong. The app does not force a final annotation when a session ends; a candidate
that has not been received before Stop is not saved.

The new reader accepts the previous local library schema. Once opt-in or
Auvie provenance has been recorded, an older strict APK may reject that library.
Turning automatic memory off stops capture and recap but does not remove
provenance. Existing consent is not expanded silently. Do not blindly downgrade the APK or reset the library to repair an
older build; preserve the local data and continue with a compatible reader.

## Expanded automatic memory and local review

A separate explicit opt-in enables expanded automatic memory: a startup recap
of at most six Auvie-saved notes and four open eligible tasks, with an aggregate
6,144 UTF-8 byte bound, and up to twelve attempted candidates in an active
session (at least four seconds apart). Standard automatic memory remains at two
notes, two open tasks, a 2,048-byte bound, and four attempts. Manual context
selection stays at its original limits. All startup context is still historical
reference, never permission to control the device. No full transcript or
additional service is introduced.

The local library identifies redundant or potentially outdated entries for
review. Similar titles or goals are not proof that an entry is obsolete:
review the exact entries before archiving a suggestion. This is reversible and
never automatically deletes information, modifies pinned or active tasks, or
resurrects an archived duplicate. Archived entries still count against local
storage quotas; archiving helps organize recall rather than freeing space.


## Manual tasks

Both permissions default to off. In **Settings → Memory & tasks**, enable Automatic memory
and Read my manual tasks to include open manual tasks in the same
bounded recap as Auvie tasks. Manual notes remain excluded. The recap may be
partial. Start a new Home session after changing permissions.

Edit my manual tasks requires sharing and Edit tasks Auvie saved.
Revoking either turns manual editing off. Disabling automatic memory clears
both permissions. Manual tasks retain their origin after an update.
Eligible recalled tasks get random references for this session only.
Auvie can update or complete a task like `Budget < 100 $` without copying its
text. The phone appends new progress locally and filters new text as before.
Read-only tasks have no reference. Tasks created in the same session still
use exact field matching. No permanent task ID is sent.
Selected context still has no writeback. Older files need no conversion.

## Auvie task management

A separate default-off consent allows Auvie to update the progress and next step
of its own open tasks, mark them complete, and archive completed tasks on an
explicit request. Existing automatic-memory consent does not enable mutation.
Pausing or disabling memory prevents mutation; disabling automatic memory
also clears task-management consent. Only tasks delivered in the current
scoped startup recap or created successfully in the same live session are
eligible. Without the extra permissions above, manual tasks stay private. Ambiguous, unrecognized, stale, and already archived tasks
are rejected. The exact previous task fields, current account/space, store
version, session receipt and generation are rechecked before saving.

Progress updates preserve earlier progress (append a concise new fact within
the bounded card); the next step can change to reflect the user's stated
plan. Completing a task preserves its description, and pinned tasks may be
completed but not archived by Auvie. Archiving marks a completed task hidden
without deleting it; restore it from the local library if needed. No action
authorizes device control. Auvie may misinterpret a statement, so review and
correct any affected entry. The model is instructed to act only on clear
current-session user statements, and to ask instead of guessing an ambiguous
task. This does not prove the user's actual words independently. No additional
service, credentials or transcript storage is introduced.
