-- KEYS: pending session, email reservation. Standalone Redis, not Redis Cluster.
-- ARGV: operation, server Clock epoch millis, immutable owner binding, operation arguments.
local operation = ARGV[1]
local now = tonumber(ARGV[2])
if not now then return {'UNAVAILABLE'} end

if operation == 'CREATE' then
    if redis.call('EXISTS', KEYS[1]) == 1 or redis.call('EXISTS', KEYS[2]) == 1 then
        return {'EXISTS'}
    end
    local expires = tonumber(ARGV[6])
    if not expires or expires <= now or expires - now > 300000 then return {'UNAVAILABLE'} end
    redis.call('HSET', KEYS[1], 'payload', ARGV[4], 'proof', ARGV[5], 'binding', ARGV[3],
        'expires', ARGV[6], 'resend', tostring(now + 60000), 'attempts', '0', 'state', 'OPEN')
    redis.call('PEXPIREAT', KEYS[1], expires)
    redis.call('SET', KEYS[2], KEYS[1], 'PXAT', expires)
    return {'OK', ARGV[4], ''}
end

if redis.call('EXISTS', KEYS[1]) == 0 then return {'INVALID'} end
local expires = tonumber(redis.call('HGET', KEYS[1], 'expires'))
if not expires or now >= expires then return {'INVALID'} end
if redis.call('HGET', KEYS[1], 'binding') ~= ARGV[3] then return {'FORBIDDEN'} end
local state = redis.call('HGET', KEYS[1], 'state')

if operation == 'RELEASE' or operation == 'FINISH' then
    if state ~= 'CLAIMED' or redis.call('HGET', KEYS[1], 'claim') ~= ARGV[4] then return {'BUSY'} end
    if operation == 'FINISH' then
        redis.call('DEL', KEYS[1])
        if redis.call('GET', KEYS[2]) == KEYS[1] then redis.call('DEL', KEYS[2]) end
    else
        redis.call('HSET', KEYS[1], 'state', 'OPEN')
        redis.call('HDEL', KEYS[1], 'claim')
    end
    return {'DONE'}
end
-- Correct-code recovery exposes the frozen claim only to its existing owner. It
-- never unlocks it: the coordinator must consult the committed DB receipt.
if operation == 'RECOVER' then
    if state ~= 'CLAIMED' then return {'BUSY'} end
    local expected = redis.call('HGET', KEYS[1], 'proof')
    if not expected or #expected ~= 64 or #ARGV[4] ~= 64 then return {'UNAVAILABLE'} end
    local difference = 0
    for index = 1, 64 do
        difference = bit.bor(difference, bit.bxor(string.byte(expected, index), string.byte(ARGV[4], index)))
    end
    if difference ~= 0 then
        local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
        if attempts >= 5 then redis.call('HSET', KEYS[1], 'state', 'LOCKED') end
        return {'OTP_INVALID'}
    end
    return {'OK', redis.call('HGET', KEYS[1], 'payload'), redis.call('HGET', KEYS[1], 'claim')}
end
if state == 'CLAIMED' then return {'BUSY'} end
if state ~= 'OPEN' then return {'OTP_INVALID'} end

local payload = redis.call('HGET', KEYS[1], 'payload')
if not payload then return {'UNAVAILABLE'} end
if operation == 'UPDATE' then
    local data = cjson.decode(payload)
    data.passwordHash = ARGV[4]
    payload = cjson.encode(data)
    redis.call('HSET', KEYS[1], 'payload', payload)
elseif operation == 'CLAIM' then
    local expected = redis.call('HGET', KEYS[1], 'proof')
    if not expected or #expected ~= 64 or #ARGV[4] ~= 64 then return {'UNAVAILABLE'} end
    local difference = 0
    for index = 1, 64 do
        difference = bit.bor(difference, bit.bxor(string.byte(expected, index), string.byte(ARGV[4], index)))
    end
    if difference ~= 0 then
        local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
        if attempts >= 5 then redis.call('HSET', KEYS[1], 'state', 'LOCKED') end
        return {'OTP_INVALID'}
    end
    redis.call('HSET', KEYS[1], 'state', 'CLAIMED', 'claim', ARGV[5])
    return {'OK', payload, ARGV[5]}
elseif operation == 'RESEND' then
    local resend = tonumber(redis.call('HGET', KEYS[1], 'resend'))
    if not resend then return {'UNAVAILABLE'} end
    if now < resend then return {'COOLDOWN', tostring(resend - now)} end
    local data = cjson.decode(payload)
    data.resendAt = ARGV[4]
    payload = cjson.encode(data)
    redis.call('HSET', KEYS[1], 'payload', payload, 'resend', tostring(math.min(expires, now + 60000)))
elseif operation ~= 'READ' then
    return {'UNAVAILABLE'}
end
-- HSET preserves the original expiry; attempts and immutable owner data are unchanged.
return {'OK', payload, ''}
