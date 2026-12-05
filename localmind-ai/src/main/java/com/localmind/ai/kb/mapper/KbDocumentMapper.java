package com.localmind.ai.kb.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.localmind.ai.kb.entity.KbDocument;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface KbDocumentMapper extends BaseMapper<KbDocument> {
}
