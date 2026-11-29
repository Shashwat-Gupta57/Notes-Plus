const DAY = 24 * 60 * 60 * 1000;

/** Whether a note in the bin since `trashed` has been there its `days` (the apps' Bin.expired). */
export const expired = (trashed, days, now) => trashed > 0 && now - trashed >= days * DAY;

/** Days it has left there, at least 1 until it goes. */
export const left = (trashed, days, now) => Math.max(1, Math.ceil((trashed + days * DAY - now) / DAY));
