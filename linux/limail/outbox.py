"""Sends what waits in the Postausgang (card 09869717) – when the app opens, on every sync and as soon as the computer
is online again. Oldest first; without a connection it stops and tries later. Twin of Outbox.kt."""

import time

from .mail import draft as drafts
from .mail.client import NoConnection


def flush(store, backend, sent=lambda: None):
    """Returns True when everything due left; False when the connection is still missing."""
    now = int(time.time() * 1000)
    for q in [q for q in store.outbox() if q.send_at <= now]:   # "Später senden": only once it is time
        d = drafts.decode(q.draft)
        if d is None:
            store.unqueue(q.id)
            continue
        try:
            problem = backend.send(d)
        except NoConnection as error:
            if error.reason:
                store.set_queue_problem(q.id, error.reason)
            return False
        # Refused for good (wrong address, password …): it stays, with the reason, for the user to fix.
        if problem is None:
            store.unqueue(q.id)
            sent()
        else:
            store.set_queue_problem(q.id, problem)
    return True
