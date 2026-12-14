import { PRODUCTION_ORIGIN } from './lib/site';

export { matchPatternsFor, PRODUCTION_ORIGIN } from './lib/site';

/** Only the Wave player path may use the session bridge. */
export const SITE_ORIGINS = [PRODUCTION_ORIGIN, ...((process.env.WAVE_STORE_BUILD || process.env.OPENTUNE_STORE_BUILD) === '1' ? [] : ['http://localhost:5173'])];
