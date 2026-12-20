package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.FiftyFiftyResponse;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;
import java.util.List;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface FiftyFiftyMapper {
    @Mapping(target = "eliminatedOptions", source = "use", qualifiedByName = "eliminatedOptions")
    FiftyFiftyResponse toResponse(GameFiftyFiftyUse use);

    @Named("eliminatedOptions")
    default List<String> eliminatedOptions(GameFiftyFiftyUse use) {
        return List.of(use.getEliminatedOptionOne(), use.getEliminatedOptionTwo());
    }
}
