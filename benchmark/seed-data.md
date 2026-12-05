# 压测造数说明（T-LM-TR-46）

本文给出**可选**的 SQL / Redis 造数步骤：100 个压测账号、1 张秒杀活动、100 张优惠券，以及
`benchmark/localmind-bench.jmx` 运行前必须满足的数据状态。

> 所有命令只针对**本地压测库**。不要在生产库执行 `UPDATE product SET stock = ...` 或
> `DELETE FROM seckill_order`。
>
> 脚本默认只用**一个**账号（`13700000001/User@12345`）。100 个账号是为后续“每线程独立账号”
> 改造或人工验证准备的；当前 JMX 不读取它们（原因见第 6 节）。

## 0. 连接

```powershell
mysql -h 127.0.0.1 -P 3307 -u localmind -p localmind
# 提示 Enter password: 输入 localmind
```

Redis（另开一个终端）：

```powershell
redis-cli -p 6379 PING
# PONG
```

若 `mysql` / `redis-cli` 不在 `PATH`，使用便携栈里的绝对路径（见
[`../docs/dev/local-stack.md`](../docs/dev/local-stack.md)），或 `docker exec -it <容器名> ...`。

## 1. 前置检查：种子数据存在

```sql
SELECT id, phone, role, status FROM `user` WHERE phone = '13700000001';
SELECT id, name FROM shop ORDER BY id;
SELECT id, shop_id, name, stock, status FROM product ORDER BY id;
```

期望：普通用户存在、店铺「阿香米线（厦门软件园店）」存在、商品 1/2/3 存在且 `status=1`。
如果库不是全新的，记下实际的 `shop_id` / `product_id`，回填 JMX 的用户定义变量。

下文统一假设：

| 变量 | 值 |
|---|---|
| `shopId` | `1` |
| `productId` | `1`（招牌过桥米线） |
| `activityId` | `1` |
| 压测账号 | `13700000001` / `User@12345` |

## 2. 造 100 个用户

所有压测账号复用种子用户的 BCrypt 哈希，因此密码统一为 `User@12345`。先取出哈希：

```sql
SELECT password_hash FROM `user` WHERE phone = '13700000001';
```

用存储过程批量插入（MySQL 8.0；`DELIMITER` 只适用于 `mysql` 命令行客户端，Navicat 等 GUI 需
去掉 `DELIMITER` 或改用手写循环）：

```sql
DROP PROCEDURE IF EXISTS seed_bench_users;

DELIMITER $$
CREATE PROCEDURE seed_bench_users(IN n INT)
BEGIN
  DECLARE i INT DEFAULT 1;
  DECLARE h VARCHAR(100);

  SELECT password_hash INTO h
  FROM `user`
  WHERE phone = '13700000001';

  IF h IS NULL THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = '种子用户 13700000001 不存在，请先启动应用完成初始化';
  END IF;

  WHILE i <= n DO
    INSERT INTO `user` (phone, password_hash, nickname, role, status)
    VALUES (
      CONCAT('136', LPAD(i, 8, '0')),   -- 13600000001 ... 13600000100
      h,
      CONCAT('压测用户', i),
      'USER',
      1
    )
    ON DUPLICATE KEY UPDATE
      password_hash = VALUES(password_hash),
      status = 1;
    SET i = i + 1;
  END WHILE;
END$$
DELIMITER ;

CALL seed_bench_users(100);
DROP PROCEDURE seed_bench_users;
```

校验：

```sql
SELECT COUNT(*) AS bench_users
FROM `user`
WHERE phone LIKE '136%' AND status = 1;
-- 期望 100
```

> 手机号规则：`136` + 8 位序号，固定 11 位。重复执行不会报错（`ON DUPLICATE KEY UPDATE`），
> 只会把已有压测账号重置为启用状态。

## 3. 造秒杀活动

### 3.1 插入/覆盖活动

活动必须是 `status=1`（ONLINE），且 `start_at <= NOW() <= end_at`，否则
`SeckillGrabService` 直接返回 `40900`（“活动未开始或已结束”）。

```sql
INSERT INTO seckill_activity
  (id, shop_id, product_id, seckill_price, stock, start_at, end_at, status)
VALUES
  (1, 1, 1, 9.90, 1000,
   NOW() - INTERVAL 10 MINUTE,
   NOW() + INTERVAL 1 DAY,
   1)
ON DUPLICATE KEY UPDATE
  shop_id = VALUES(shop_id),
  product_id = VALUES(product_id),
  seckill_price = VALUES(seckill_price),
  stock = VALUES(stock),
  start_at = VALUES(start_at),
  end_at = VALUES(end_at),
  status = 1;
```

校验：

```sql
SELECT id, shop_id, product_id, seckill_price, stock,
       start_at, end_at, status,
       (NOW() BETWEEN start_at AND end_at) AS in_window
FROM seckill_activity
WHERE id = 1;
-- 期望 status=1, in_window=1
```

### 3.2 预热 Redis（**必须手工执行**）

后端的 `SeckillPreheatJob` 每 60 秒只预热“**尚未开始、且开始时间在 5 分钟内**”的活动；对于
**已经开始**的活动它不会补库存。上面的活动 `start_at` 在过去，所以自动预热不会生效，必须手工写入：

```powershell
redis-cli -p 6379 SET "seckill:stock:1" 1000
redis-cli -p 6379 DEL "seckill:users:1"
```

校验：

```powershell
redis-cli -p 6379 GET "seckill:stock:1"     # "1000"
redis-cli -p 6379 EXISTS "seckill:users:1" # (integer) 0
```

> Key 就是 `seckill:stock:` / `seckill:users:` 直接拼活动 ID，**没有** `{}` 花括号。
> 如果改过 `activityId`，两处数字都要跟着改。
>
> 活动库存以 Redis 为准：DB 的 `seckill_activity.stock` 只是初始值/对账依据。改 DB 后如果
> Redis key 已存在，Lua 会继续用旧值，所以重跑前一定重新 `SET`。

## 4. 造 100 张优惠券（可选）

订单接口 `CreateOrderRequest` 支持 `couponId`，但当前 JMX 的 body **没有**带券（金额无关，压测
重点是下单链路）。需要验证用券路径时，造券后把 `couponId` 加进场景 C 的 body。

### 4.1 建券模板

```sql
DELETE uc FROM user_coupon uc
JOIN coupon_template ct ON ct.id = uc.template_id
WHERE ct.name = '压测满减券';

DELETE FROM coupon_template WHERE name = '压测满减券';

INSERT INTO coupon_template
  (shop_id, name, type, threshold_amount, discount_amount, discount_rate,
   total, remaining, valid_from, valid_to, status)
VALUES
  (1, '压测满减券', 'FULL_REDUCTION', 20.00, 5.00, NULL,
   1000, 1000,
   NOW() - INTERVAL 1 DAY,
   NOW() + INTERVAL 30 DAY,
   1);

SET @tpl := LAST_INSERT_ID();
SELECT @tpl AS coupon_template_id;
```

字段说明：`type` 取 `FULL_REDUCTION`（满减）或 `DISCOUNT`（折扣）；满减用
`threshold_amount` + `discount_amount`，折扣用 `discount_rate`；`status=1` 表示启用。

### 4.2 发给 100 个压测账号

```sql
INSERT INTO user_coupon
  (user_id, template_id, status, received_at, expire_at)
SELECT u.id, @tpl, 'UNUSED', NOW(), NOW() + INTERVAL 30 DAY
FROM `user` u
WHERE u.phone LIKE '136%' AND u.status = 1
ON DUPLICATE KEY UPDATE
  status = 'UNUSED',
  expire_at = VALUES(expire_at);
```

`user_coupon` 有 `UNIQUE(user_id, template_id)`，同一用户重复领同一张券不会产生重复行。

校验：

```sql
SELECT COUNT(*) AS issued
FROM user_coupon
WHERE template_id = @tpl;
-- 期望 100
```

## 5. 场景 C 的库存与清理

场景 C 为 `50 线程 × 5 循环 = 250` 笔订单，每笔扣 1 件。种子商品 1 只有 100 件，必须先抬高：

```sql
UPDATE product SET stock = 100000 WHERE id = 1;
```

校验：

```sql
SELECT id, name, stock, status FROM product WHERE id = 1;
```

每次重跑前建议执行（否则订单越积越多、库存逐渐被扣）：

```sql
UPDATE product SET stock = 100000 WHERE id = 1;

-- 场景 B 同一账号只能成功一次，重跑前清掉它的秒杀单
DELETE FROM seckill_order
WHERE activity_id = 1
  AND user_id = (SELECT id FROM `user` WHERE phone = '13700000001');

-- 可选：清掉该账号的历史订单（order_item 先删）
DELETE oi FROM order_item oi
JOIN orders o ON o.id = oi.order_id
WHERE o.user_id = (SELECT id FROM `user` WHERE phone = '13700000001');

DELETE FROM orders
WHERE user_id = (SELECT id FROM `user` WHERE phone = '13700000001');
```

Redis 也要重置：

```powershell
redis-cli -p 6379 SET "seckill:stock:1" 1000
redis-cli -p 6379 DEL "seckill:users:1"
# 限流计数（TTL 60 秒）：刚跑完立刻重跑会被 429 挡住
redis-cli -p 6379 --scan --pattern "seckill:req:*" |
  ForEach-Object { redis-cli -p 6379 DEL $_ }
```

限流 key 是 `seckill:req:{userId}:{activityId}`，`userId` 是数据库主键。想只清当前账号，先查 ID：

```sql
SELECT id FROM `user` WHERE phone = '13700000001';
-- 假设得到 4，则：redis-cli -p 6379 DEL "seckill:req:4:1"
```

> 如果只想重跑场景 A（只读），不需要清理任何数据。

## 6. 关于 100 个账号与当前脚本

当前 JMX 按任务要求是**单账号**：

- setUp 线程组只有 1 个线程，登录一次，token 通过全局属性共享给所有场景；
- 场景 B 的 200 个线程都用这个 token，因此会命中后端限流（`seckill:req:{userId}:{activityId}`，
  20 次/60 秒）和 `seckill_order` 的 `UNIQUE(activity_id, user_id)`。预期大部分请求是
  `42900/40900`，**不代表秒杀吞吐**。

用 100 个账号做真实并发需要改造脚本，最小改法是给每个场景线程组加 **CSV Data Set Config**
（`phone,password` 两列），并把登录请求从 setUp 移到每个线程组内部（每线程登录一次，token 存
线程变量），否则 setUp 的单线程只会产生一个 token。改造后：

- 场景 B 应把线程数控制在账号数以内，或准备与线程数相同的账号；
- 每个账号仍受 20 次/60 秒限流，200 线程并发需要约 10 个账号才能让请求都进入 Lua；
- 真正的容量结论需要多机施压，避免压测机与被测机抢同一台 12 核机器。

这一步不在 T-LM-TR-46 的交付范围内，仅作为后续复测建议记录。

## 7. 一键检查清单

执行压测前逐项确认：

- [ ] 后端 `http://127.0.0.1:18080/actuator/health` 返回 `UP`
- [ ] MySQL 3307、Redis 6379、Kafka 9092 均可用
- [ ] `shopId=1`、`productId=1` 存在且商品 `status=1`
- [ ] `product.stock >= 100000`（场景 C）
- [ ] `seckill_activity id=1` 的 `status=1` 且当前时间在活动窗口内
- [ ] Redis `seckill:stock:1` 有值（建议 1000），`seckill:users:1` 已清空
- [ ] Redis 无残留 `seckill:req:*`（或已等待 60 秒）
- [ ] 压测账号 `13700000001/User@12345` 能登录，且没有历史秒杀单
- [ ] `benchmark/results/` 已清空旧的 `*.csv` / `*.jtl` / `html/`

对应 SQL 汇总：

```sql
UPDATE product SET stock = 100000 WHERE id = 1;

INSERT INTO seckill_activity
  (id, shop_id, product_id, seckill_price, stock, start_at, end_at, status)
VALUES
  (1, 1, 1, 9.90, 1000, NOW() - INTERVAL 10 MINUTE, NOW() + INTERVAL 1 DAY, 1)
ON DUPLICATE KEY UPDATE
  stock = VALUES(stock),
  start_at = VALUES(start_at),
  end_at = VALUES(end_at),
  status = 1;

DELETE FROM seckill_order
WHERE activity_id = 1
  AND user_id = (SELECT id FROM `user` WHERE phone = '13700000001');
```

```powershell
redis-cli -p 6379 SET "seckill:stock:1" 1000
redis-cli -p 6379 DEL "seckill:users:1"
```
