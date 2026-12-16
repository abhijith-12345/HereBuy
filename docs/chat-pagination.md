# Chat message pagination

Opening a conversation requests its latest 30 encrypted messages and scrolls to the
bottom after those messages arrive. Older messages load one page at a time when
the user scrolls upward near the beginning of the loaded history. A top button
also allows loading history when the current page is shorter than the screen.

The visible message and its offset are retained when earlier messages are
prepended. Loading, retry, and end-of-history states follow server metadata;
an exactly full final page does not leave a redundant load button. Loading older
history uses a separate cursor from polling for new messages. Reopening a chat
clears both cursors and starts from the latest page again. Requests from a prior
opening are cancelled and checked against the current history generation.

The timeline applies its bottom position during layout and keeps following it
through initial receipt, image, and marketplace updates until the user touches
the history. This prevents overlapping updates from cancelling the initial jump
and leaving the last few messages below the viewport. Earlier pages are fetched
within 600dp of the top and inserted after scrolling has been idle for 100ms,
preserving the visible message without interrupting a fling. Loading changes only
the history button; attachment visibility checks run at most once per frame.

Reopening a previously loaded conversation first restores up to 30 verified
messages from an account-scoped AES-GCM encrypted snapshot in Android's private
no-backup directory. Android Keystore protects the encryption key. Snapshots
must match the account, peer, conversation, local key version and locally trusted
safety number; failed verification or unrelated messages are never cached.
Storage is limited to 50 conversations per account. Attachment files and business
cards are not included in this preview cache.

Saved history appears at its bottom with an updating/offline/retry notice. Its
load does not wait for network identity checks or listing details. The latest
server page replaces the snapshot and initializes pagination, so a long offline
gap cannot create missing pages between cached and new messages. Product details
load separately, and message fetching overlaps conversation/trust checks. A
first-ever open still requires the network; older history continues to use the
paginated API. Corrupt or missing cache files fall back to that same API.

## API

`GET /api/v1/chat/conversations/{id}/messages`

- `limit`: 1–100; defaults to 100 for existing clients. Android requests 30.
- No cursor: latest page, returned in chronological order.
- `before={message_id}`: the preceding page, returned in chronological order.
- `after={message_id}`: the next page of newer messages, in chronological order.
- `before` and `after` cannot be combined.
- Response: `messages` and `has_more`. The latter describes whether another page
  exists in the requested direction (older for latest/before, newer for after).

Queries use timestamp plus message ID to handle identical timestamps without
skipping or repeating messages. Only one extra row is fetched to determine
`has_more`. Existing participant and cursor ownership checks still apply,
including conversations whose history spans legacy product threads. Ciphertext
and signed message envelopes are unchanged. No database migration is needed.

This change paginates messages within a conversation. The inbox conversation list
and marketplace/pickup metadata endpoints retain their existing behavior.

## Validation

- Backend: all 80 tests passed. New cases cover latest-page selection, traversal
  without duplicates, multi-page new-message bursts, timestamp ties, empty and
  exactly full final pages, shared legacy history, limits, and cursor access.
- Android: all 39 unit tests passed. Cases cover independent history/live
  cursors, exhaustion, reset/reopening, empty chats, response metadata, encrypted
  snapshot round trips, recent-page bounds, account/trust isolation, corruption,
  rejection of unverified messages, and replacement across offline gaps.
- Debug APK built successfully; backend restarted and health/API schema checked.
- Physical scrolling and rapid conversation switching still need manual checks.

Manual checks: open a conversation with more than 30 messages, verify the latest
message is visible, scroll up through multiple pages, and confirm the visible
message stays in place. Receive a new message while browsing history, then reopen
the chat and verify it starts at the latest message. Also check an empty chat,
network failure/retry while loading history, and keyboard open/close behavior.
