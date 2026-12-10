package com.zenflip.focus;

import androidx.lifecycle.ViewModel;

public class ZenFlipViewModel extends ViewModel {
    private int selectedTab = 0;
    private String selectedExamFilter = "All";
    private String appSearchQuery = "";

    public int getSelectedTab() {
        return selectedTab;
    }

    public void setSelectedTab(int selectedTab) {
        this.selectedTab = selectedTab;
    }

    public String getSelectedExamFilter() {
        return selectedExamFilter;
    }

    public void setSelectedExamFilter(String selectedExamFilter) {
        this.selectedExamFilter = selectedExamFilter == null ? "All" : selectedExamFilter;
    }

    public String getAppSearchQuery() {
        return appSearchQuery;
    }

    public void setAppSearchQuery(String appSearchQuery) {
        this.appSearchQuery = appSearchQuery == null ? "" : appSearchQuery;
    }
}
