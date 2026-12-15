package com.ktg.mes.optimization.push;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.dv.domain.DvMachinery;
import com.ktg.mes.dv.mapper.DvMachineryMapper;
import com.ktg.mes.dv.service.IDvMachineryService;
import com.ktg.mes.dv.service.impl.DvMachineryServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.Mockito.*;

class MachineryUpdateTest
{
    @Test
    void sharedUpdateOnlyNotifiesOnSuccess()
    {
        DvMachineryServiceImpl service = new DvMachineryServiceImpl();
        DvMachineryMapper mapper = mock(DvMachineryMapper.class);
        MesCacheManager cache = mock(MesCacheManager.class);
        ScreenEventPublisher screen = mock(ScreenEventPublisher.class);
        ReflectionTestUtils.setField(service, "dvMachineryMapper", mapper);
        ReflectionTestUtils.setField(service, "cache", cache);
        ReflectionTestUtils.setField(service, "screen", screen);
        DvMachinery machine = new DvMachinery();
        machine.setMachineryCode("M1");
        when(mapper.updateDvMachinery(machine)).thenReturn(0, 1);
        service.updateDvMachinery(machine);
        verifyNoInteractions(cache, screen);
        service.updateDvMachinery(machine);
        verify(cache).clearAfterCommit(IDvMachineryService.LIST_CACHE);
        verify(screen).publish("machinery", "edit", "machineryCode", "M1");
    }
}
