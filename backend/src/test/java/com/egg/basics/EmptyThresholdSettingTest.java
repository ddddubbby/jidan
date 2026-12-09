package com.egg.basics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import com.egg.basics.OptionService.OptionView;
import com.egg.basics.Options.Group;
import com.egg.common.ApiException;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** FB-7：空秤阈值在系统设置页维护，高级选项页不再出现；APP 照旧从 bootstrap 的 settings 里取到它。 */
class EmptyThresholdSettingTest {

    static final String KEY = "weigh.empty-below-jin";

    OptionMapper mapper = mock(OptionMapper.class);
    OptionService service = new OptionService(mapper, new TransactionTemplate(mock(PlatformTransactionManager.class)));

    @Test
    void settingsPageShowsItWithDefaultTenJin() {
        when(mapper.selectList(any())).thenReturn(List.of());

        List<OptionView> settings = service.view(Group.SETTING);

        assertThat(settings).filteredOn(o -> o.key().equals(KEY)).singleElement().satisfies(o -> {
            assertThat(o.name()).isEqualTo("空秤阈值（斤）");
            assertThat(o.hint()).isEqualTo("净重低于它视为空秤，不记箱");
            assertThat(o.value()).isEqualTo("10");
        });
    }

    @Test
    void advancedOptionsPageNoLongerShowsIt() {
        when(mapper.selectList(any())).thenReturn(List.of());

        assertThat(service.view(Group.ADAPTER, Group.POLICY)).extracting(OptionView::key).doesNotContain(KEY);
    }

    @Test
    void savingFromSettingsStoresIt() {
        service.update(Map.of(KEY, "100"), 1L, Group.SETTING);

        verify(mapper).upsert(eq(KEY), eq("100"), eq(1L), any());
    }

    @Test
    void savingFromAdvancedOptionsIsRefused() {
        assertThatThrownBy(() -> service.update(Map.of(KEY, "100"), 1L, Group.ADAPTER, Group.POLICY))
                .isInstanceOf(ApiException.class);

        verify(mapper, never()).upsert(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void storedValueReachesTheAppThroughSettings() {
        Option row = new Option();
        row.optKey = KEY;
        row.optValue = "100";
        when(mapper.selectList(any())).thenReturn(List.of(row));

        assertThat(service.values(Group.SETTING)).containsEntry(KEY, "100");
        assertThat(service.values(Group.ADAPTER, Group.POLICY)).doesNotContainKey(KEY);
    }
}
