package app.snapsync.ui.state

/**
 * The longest event name the backend accepts.
 *
 * **The backend's rule, mirrored — not a second rule.** `api/src/validators.ts` holds the authority
 * (`MAX_EVENT_NAME_LENGTH`); this is the client's copy of it, so the name field can cap typing and make
 * an over-long name unreachable rather than rejected on a round trip. `EventNameLimitTest` asserts the
 * two agree, because a mirror nobody checks is just a second rule with a shared value today.
 *
 * One constant, because both surfaces that collect a name — the create form and the rename dialog — cap at it: a copy
 * in each could drift with nothing to say so.
 */
const val EVENT_NAME_MAX_LENGTH = 100
