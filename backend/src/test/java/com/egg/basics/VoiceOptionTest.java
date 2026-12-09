package com.egg.basics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import com.egg.basics.Options.Group;
import com.egg.common.ApiException;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** FB-11：语音播报是高级选项“作业策略”里的开关，默认开，随 bootstrap 下发给 APP。 */
class VoiceOptionTest {

    static final String KEY = "feedback.voice";

    OptionMapper mapper = mock(OptionMapper.class);
    OptionService service = new OptionService(mapper, new TransactionTemplate(mock(PlatformTransactionManager.class)));

    @Test
    void advancedOptionsShowItOnByDefaultUnderWorkPolicy() {
        when(mapper.selectList(any())).thenReturn(List.of());

        assertThat(service.view(Group.ADAPTER, Group.POLICY)).filteredOn(o -> o.key().equals(KEY)).singleElement()
                .satisfies(o -> {
                    assertThat(o.group()).isEqualTo("POLICY");
                    assertThat(o.groupName()).isEqualTo("作业策略");
                    assertThat(o.name()).isEqualTo("语音播报");
                    assertThat(o.defaultValue()).isEqualTo("on");
                    assertThat(o.value()).isEqualTo("on");
                });
        assertThat(service.view(Group.SETTING)).extracting(OptionService.OptionView::key).doesNotContain(KEY);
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
        assertThatThrownBy(() -> def.normalize("false")).isInstanceOf(ApiException.class);
    }
}
