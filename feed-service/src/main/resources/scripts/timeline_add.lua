-- Adds one post to a timeline: fan-out on write, or a celebrity's own timeline.
-- KEYS[1]  the timeline (a sorted set: post id -> posted-at millis)
-- ARGV[1]  score (posted-at millis)   ARGV[2]  post id   ARGV[3]  entries to keep   ARGV[4]  ttl millis
--
-- Always adds, even to a timeline that is not cached: skipping cold timelines would let a rebuild
-- that read MongoDB just before this post was written miss it. A timeline created here has no
-- "complete" marker, so its first read still rebuilds it from MongoDB, merging, not replacing.
redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2])
-- Only a new key gets an expiry: posts arriving must not keep an unread timeline alive for ever
if redis.call('PTTL', KEYS[1]) < 0 then
  redis.call('PEXPIRE', KEYS[1], ARGV[4])
end
-- Keep the newest entries and the marker (scored +inf, so it is never the one trimmed)
redis.call('ZREMRANGEBYRANK', KEYS[1], 0, -(tonumber(ARGV[3]) + 2))
return 1
