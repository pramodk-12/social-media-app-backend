-- Token bucket, run inside Redis as one atomic step: no other command on this key can run between
-- the read and the write, so concurrent requests from one client can never both take the last token.
--
-- KEYS[1]  the client's bucket (a hash: tokens, at)
-- ARGV[1]  capacity: the most tokens the bucket holds, which is also the largest burst allowed
-- ARGV[2]  refill rate, in tokens per millisecond
-- Returns  {1 if allowed else 0, tokens left (rounded down), milliseconds until a token is free (0 if allowed)}
local capacity = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])

-- Redis's clock, not the caller's: gateway replicas whose clocks drift apart still share one timeline
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'at')
local tokens = tonumber(bucket[1])
local at = tonumber(bucket[2])
if tokens == nil or at == nil then
  tokens = capacity
  at = now
end
-- Refill for the time since the last request, instead of a timer: an idle bucket costs nothing
tokens = math.min(capacity, tokens + math.max(0, now - at) * rate)

local allowed = 0
local wait = 0
if tokens >= 1 then
  allowed = 1
  tokens = tokens - 1
else
  wait = math.ceil((1 - tokens) / rate)
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'at', now)
-- Set on every call, in the same atomic step: the bucket can never be left without an expiry.
-- After this long it would be full again anyway, so a missing key and an expired one mean the same
redis.call('PEXPIRE', KEYS[1], math.ceil(capacity / rate))
return {allowed, math.floor(tokens), wait}
