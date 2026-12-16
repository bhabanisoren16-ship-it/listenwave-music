import { test } from 'node:test';
import assert from 'node:assert/strict';
import { isAllowedSpotifyNavigation, isSessionValue, isSpotifyCookie } from './spotifyPolicy.ts';

test('spotify cookie check accepts secure sp_dc only on exact spotify.com domains', () => {
  assert.equal(isSpotifyCookie({ name: 'sp_dc', domain: '.spotify.com', secure: true }), true);
  assert.equal(isSpotifyCookie({ name: 'sp_dc', domain: 'open.spotify.com', secure: true }), true);
  assert.equal(isSpotifyCookie({ name: 'sp_dc', domain: 'spotify.com', secure: true }), true);
  assert.equal(isSpotifyCookie({ name: 'sp_dc', domain: 'evilspotify.com', secure: true }), false);
  assert.equal(isSpotifyCookie({ name: 'sp_dc', domain: 'spotify.com.attacker.test', secure: true }), false);
  assert.equal(isSpotifyCookie({ name: 'sp_dc', domain: '.spotify.com', secure: false }), false);
  assert.equal(isSpotifyCookie({ name: 'other', domain: '.spotify.com', secure: true }), false);
});

test('spotify session value check rejects short or unsafe tokens', () => {
  assert.equal(isSessionValue('A'.repeat(40)), true);
  assert.equal(isSessionValue('short'), false);
  assert.equal(isSessionValue('bad;token=12345678901234567890'), false);
});

test('spotify navigation check restricts to HTTPS on Spotify and federated OAuth providers', () => {
  assert.equal(isAllowedSpotifyNavigation('https://accounts.spotify.com/login'), true);
  assert.equal(isAllowedSpotifyNavigation('https://accounts.google.com/o/oauth2/auth'), true);
  assert.equal(isAllowedSpotifyNavigation('http://accounts.spotify.com/login'), false);
  assert.equal(isAllowedSpotifyNavigation('https://spotify.com.evil.example/'), false);
  assert.equal(isAllowedSpotifyNavigation('file:///etc/passwd'), false);
});
