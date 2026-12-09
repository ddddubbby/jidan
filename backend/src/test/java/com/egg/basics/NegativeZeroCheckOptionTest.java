package com.egg.basics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import com.egg.basics.OptionService.OptionView;
import com.egg.basics.Options.Group;
import com.egg.common.ApiException;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 0.2.2-2.3：负零点检查是高级选项“设备与接口适配”里的开关，默认开，随 bootstrap 下发给 APP。 */
class NegativeZeroCheckOptionTest {

    static final String KEY = "scale.negative-zero-check";

    OptionMapper mapper = mock(OptionMapper.class);
    OptionService service = new OptionService(mapper, new TransactionTemplate(mock(PlatformTransactionManager.class)));

    @Test
    void advancedOptionsShowItOnByDefaultUnderDeviceAdaptation() {
        when(mapper.selectList(any())).thenReturn(List.of());

        assertThat(service.view(Group.ADAPTER, Group.POLICY)).filteredOn(o -> o.key().equals(KEY)).singleElement()
                .satisfies(o -> {
                    assertThat(o.group()).isEqualTo("ADAPTER");
                    assertThat(o.groupName()).isEqualTo("设备与接口适配");
                    assertThat(o.name()).isEqualTo("负零点检查");
                    assertThat(o.hint()).contains("未去皮而读数为负").contains("不亮去皮灯");
                    assertThat(o.defaultValue()).isEqualTo("on");
                    assertThat(o.value()).isEqualTo("on");
                });
    }

    @Test
    void appBootstrapCarriesIt() {
        when(mapper.selectList(any())).thenReturn(List.of());

        // BootstrapService 把这两组的值下发给 APP
        assertThat(service.values(Group.ADAPTER, Group.POLICY)).containsEntry(KEY, "on");
    }

    @Test
    void onlyOnOrOffIsAccepted() {
        Options.Def def = Options.find(KEY);

        assertThat(def.normalize("off")).isEqualTo("off");
        assertThatThrownBy(() -> def.normalize("true")).isInstanceOf(ApiException.class);
    }
}
