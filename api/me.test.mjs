import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createMeHandler } from './me.js';

function mockRes() {
  const headers = {};
  return {
    statusCode: 200,
    headers,
    body: '',
    setHeader(k, v) {
      headers[k.toLowerCase()] = v;
    },
    end(chunk) {
      this.body = chunk || '';
    },
    json() {
      return JSON.parse(this.body);
    },
  };
}

describe('/api/me protected handler', () => {
  it('rejects requests without a Bearer token with 401', async () => {
    const handler = createMeHandler();
    const res = mockRes();
    await handler({ method: 'GET', headers: {} }, res);
    assert.equal(res.statusCode, 401);
    assert.equal(res.headers['cache-control'], 'no-store');
    assert.match(res.json().error, /Missing Bearer/);
  });

  it('rejects invalid session tokens with 401', async () => {
    const handler = createMeHandler({
      createScopedClient: () => ({
        auth: {
          async getUser() {
            return { data: { user: null }, error: new Error('JWT expired') };
          },
        },
      }),
    });
    const res = mockRes();
    await handler({ method: 'GET', headers: { authorization: 'Bearer bad-token' } }, res);
    assert.equal(res.statusCode, 401);
    assert.match(res.json().error, /Invalid or expired/);
  });

  it('returns user profile and registrations when session verifies', async () => {
    const handler = createMeHandler({
      createScopedClient: () => ({
        auth: {
          async getUser(token) {
            assert.equal(token, 'valid-jwt');
            return { data: { user: { id: 'user-123', email: 'alex@example.com' } }, error: null };
          },
        },
        from(table) {
          if (table === 'profiles') {
            return {
              select() {
                return {
                  eq() {
                    return {
                      async maybeSingle() {
                        return { data: { id: 'user-123', full_name: 'Alex' }, error: null };
                      },
                    };
                  },
                };
              },
            };
          }
          return {
            select() {
              return {
                async order() {
                  return { data: [{ id: 'reg-1', device_name: 'Pixel 9' }], error: null };
                },
              };
            },
          };
        },
      }),
    });

    const res = mockRes();
    await handler({ method: 'GET', headers: { authorization: 'Bearer valid-jwt' } }, res);
    assert.equal(res.statusCode, 200);
    assert.deepEqual(res.json(), {
      authenticated: true,
      user: { id: 'user-123', email: 'alex@example.com' },
      profile: { id: 'user-123', full_name: 'Alex' },
      registrations: [{ id: 'reg-1', device_name: 'Pixel 9' }],
      schemaMissing: false,
    });
  });

  it('validates platform enum on PUT and updates authenticated user row', async () => {
    const badRes = mockRes();
    const validRes = mockRes();

    const handler = createMeHandler({
      createScopedClient: () => ({
        auth: {
          async getUser() {
            return { data: { user: { id: 'user-123', email: 'alex@example.com' } }, error: null };
          },
        },
        from() {
          return {
            upsert(row) {
              return {
                select() {
                  return {
                    async single() {
                      return { data: row, error: null };
                    },
                  };
                },
              };
            },
          };
        },
      }),
    });

    await handler(
      { method: 'PUT', headers: { authorization: 'Bearer valid-jwt' }, body: { preferred_platform: 'invalid_os' } },
      badRes,
    );
    assert.equal(badRes.statusCode, 400);

    await handler(
      {
        method: 'PUT',
        headers: { authorization: 'Bearer valid-jwt' },
        body: { full_name: 'Alex Rivera', preferred_platform: 'android', favorite_genres: ['Jazz', 'Indie'] },
      },
      validRes,
    );
    assert.equal(validRes.statusCode, 200);
    assert.equal(validRes.json().profile.full_name, 'Alex Rivera');
    assert.deepEqual(validRes.json().profile.favorite_genres, ['Jazz', 'Indie']);
  });

  it('enforces same-origin on PUT, rejects oversized payloads, and sets security headers', async () => {
    const handler = createMeHandler({
      createScopedClient: () => ({
        auth: {
          async getUser() {
            return { data: { user: { id: 'user-123', email: 'alex@example.com' } }, error: null };
          },
        },
      }),
    });

    const evilRes = mockRes();
    await handler(
      {
        method: 'PUT',
        headers: { origin: 'https://evil.example', authorization: 'Bearer valid-jwt' },
        body: { full_name: 'Hacker' },
      },
      evilRes,
    );
    assert.equal(evilRes.statusCode, 403);
    assert.equal(evilRes.headers['x-content-type-options'], 'nosniff');
    assert.equal(evilRes.headers['x-frame-options'], 'DENY');
    assert.equal(evilRes.headers['referrer-policy'], 'no-referrer');

    const bigRes = mockRes();
    await handler(
      {
        method: 'PUT',
        headers: { origin: 'https://add-free-music.vercel.app', authorization: 'Bearer valid-jwt' },
        body: { notes: 'a'.repeat(20_000) },
      },
      bigRes,
    );
    assert.equal(bigRes.statusCode, 413);
  });
});
