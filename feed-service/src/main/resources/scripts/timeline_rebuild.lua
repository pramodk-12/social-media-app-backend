-- Fills a timeline from MongoDB's newest entries and marks it complete.
-- KEYS[1]  the timeline
-- ARGV[1]  ttl millis   ARGV[2]  entries to keep   ARGV[3..]  score, post id, score, post id, ...
--
-- Adds to what is there instead of replacing it: a post fanned out while MongoDB was being read is
-- already in the set, and replacing would lose it. Marker, entries and expiry change in one atomic
-- step, so no reader sees a marked timeline that is still being filled.
for i = 3, #ARGV, 2 do
  redis.call('ZADD', KEYS[1], ARGV[i], ARGV[i + 1])
end
redis.call('ZADD', KEYS[1], '+inf', '~complete')
redis.call('PEXPIRE', KEYS[1], ARGV[1])
redis.call('ZREMRANGEBYRANK', KEYS[1], 0, -(tonumber(ARGV[2]) + 2))
return 1
