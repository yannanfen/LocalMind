package com.localmind.ai.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.localmind.ai.chat.entity.AiConversation;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AiConversationMapper extends BaseMapper<AiConversation> {
}
