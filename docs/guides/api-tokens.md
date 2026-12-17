# Personal access tokens (API tokens)

A personal access token lets a script call the API as one user, ADMIN actions included, without a browser session (issue #180; mirrors corpusminder's design).

- A token **acts as its owner with the owner's current role**. Disabling or demoting the user stops or narrows the token on the next request.
- Send `Authorization: Bearer <token>`. Token requests need no CSRF token. An invalid, revoked or expired token is a `401` (it never falls back to session or basic auth). Existing basic auth is unchanged.
- The secret (`sst_...`) is shown **once**; only its SHA-256 hash is stored. Each token has a name, optional expiry and a last-used time (refreshed at most once a minute).
- Each token request logs the user and token name, never the token.
- A token cannot create further tokens; sign in as the user (basic auth or the UI) to do that.

## UI

- `/profile/tokens` (linked from My Profile): create, list, revoke your tokens.
- `/system/tokens` (ADMIN): list and revoke anyone's.

## API

| Call | Who |
|---|---|
| `POST /api/tokens` `{"name":"ci","expiresAt":"2027-01-31T00:00:00Z"}` (expiry optional) | the signed-in user (not a token) |
| `GET /api/tokens` | own tokens |
| `GET /api/tokens/all` | ADMIN |
| `DELETE /api/tokens/{id}` | owner, or ADMIN for any |

## Example: create a token, then make an ADMIN call

```bash
# 1. create (basic auth as yourself); copy "token" from the response
curl -s -u admin:PASSWORD -H 'Content-Type: application/json' \
  -d '{"name":"coordinator"}' http://localhost:8085/api/tokens

# 2. ADMIN call with the token: list every user's tokens
curl -s -H 'Authorization: Bearer sst_XXXX' http://localhost:8085/api/tokens/all

# 3. revoke
curl -s -X DELETE -H 'Authorization: Bearer sst_XXXX' http://localhost:8085/api/tokens/42
```

Out of scope: scopes and OAuth flows.
