if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
    return -2
end

local stock = redis.call('GET', KEYS[1])
if not stock then
    return -3
end

local remaining = tonumber(stock)
if remaining == nil or remaining <= 0 then
    return -1
end

redis.call('DECR', KEYS[1])
redis.call('SADD', KEYS[2], ARGV[1])
return 1
