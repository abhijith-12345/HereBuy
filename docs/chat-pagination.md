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
- Android: all 33 unit tests passed. New cases cover independent history/live
  cursors, exhaustion, reset/reopening, empty chats, and response metadata.
- Debug APK built successfully; backend restarted and health/API schema checked.
- Physical scrolling and rapid conversation switching still need manual checks.

Manual checks: open a conversation with more than 30 messages, verify the latest
message is visible, scroll up through multiple pages, and confirm the visible
message stays in place. Receive a new message while browsing history, then reopen
the chat and verify it starts at the latest message. Also check an empty chat,
network failure/retry while loading history, and keyboard open/close behavior.
