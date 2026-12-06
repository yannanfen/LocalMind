package com.localmind.ai.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.localmind.ai.chat.entity.AiUsage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AiUsageMapper extends BaseMapper<AiUsage> {

    /**
     * 汇总全部历史用量，作为 Redis 预算计数缺失时的权威口径。
     *
     * @return 总 token 数；无记录时为 0
     */
    @Select("SELECT COALESCE(SUM(total_tokens), 0) FROM ai_usage")
    Long sumTotalTokens();

    /**
     * 汇总今日（数据库时区）用量，供运维脚本和报表复核。
     *
     * @return 今日 token 数；无记录时为 0
     */
    @Select("SELECT COALESCE(SUM(total_tokens), 0) FROM ai_usage WHERE created_at >= CURDATE()")
    Long sumTodayTokens();
}
