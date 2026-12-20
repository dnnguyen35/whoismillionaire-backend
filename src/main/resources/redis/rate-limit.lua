-- One key; ARGV = limit, window milliseconds.
-- Reply = allowed (1/0; -1 invalid state), remaining, TTL milliseconds.
-- Validate before writing: Lua scripts are isolated, not rollback transactions.
local limit = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
if #KEYS ~= 1 or #ARGV ~= 2 or not limit or not window
        or limit ~= math.floor(limit) or limit < 1 or limit > 1000000
        or window ~= math.floor(window) or window < 1000 or window > 86400000
        or string.len(KEYS[1]) > 144 then
    return {-1, 0, 0}
end

local ttl = redis.call('PTTL', KEYS[1])
if ttl == -2 or ttl == 0 then
    -- A single write initializes both value and expiry; no immortal INCR/EXPIRE gap.
    redis.call('SET', KEYS[1], '1', 'PX', ARGV[2])
    return {1, limit - 1, window}
end
if ttl < 1 or ttl > window then
    return {-1, 0, 0}
end

-- Bound reads and reject noncanonical/corrupt counters without repairing their TTL.
local size = redis.call('STRLEN', KEYS[1])
if size < 1 or size > 7 then
    return {-1, 0, 0}
end
local raw = redis.call('GET', KEYS[1])
if not string.match(raw, '^[1-9]%d*$') then
    return {-1, 0, 0}
end
local count = tonumber(raw)
if not count or count > 1000000 then
    return {-1, 0, 0}
end
if count >= limit then
    return {0, 0, ttl}
end

-- INCR preserves existing expiry. Denials never write or extend the window.
redis.call('INCR', KEYS[1])
return {1, limit - count - 1, ttl}
