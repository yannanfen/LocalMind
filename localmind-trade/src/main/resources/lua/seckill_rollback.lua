-- 秒杀失败补偿：仅当用户标记确实由本次补偿移除时才回补库存。
-- KEYS[1] = seckill:stock:{activityId}
-- KEYS[2] = seckill:users:{activityId}
-- ARGV[1] = userId
--
-- SREM 的返回值同时充当幂等闸门：同一 (activityId, userId) 重复执行时第二次
-- 移除数为 0，不会再次 INCR，库存不会被回补两遍。返回 1 表示本次真的回补了库存。
local removed = redis.call('SREM', KEYS[2], ARGV[1])
if removed == 1 then
    return redis.call('INCR', KEYS[1])
end
return 0
