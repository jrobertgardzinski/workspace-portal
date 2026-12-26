package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.fake;

import com.jrobertgardzinski.memes.domain.MemeContentIndex;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.util.Base64;
import java.util.Map;

/**
 * Memes' index of what has been posted, in a table of memes' database. No test-jar publishes one
 * (the other runners use a mock), and a mock would keep its writes through a rollback.
 */
public final class TableContentIndex implements MemeContentIndex {

    private final InMemoryTable<String, String> memeByContent;

    public TableContentIndex(FakeTransactions database) {
        this.memeByContent = new InMemoryTable<>(database);
    }

    @Override
    public String claim(byte[] data, String candidateId) {
        String content = Base64.getEncoder().encodeToString(data);
        return memeByContent.find(content).orElseGet(() -> {
            memeByContent.put(content, candidateId);
            return candidateId;
        });
    }

    @Override
    public void remove(String memeId) {
        for (Map.Entry<String, String> entry : memeByContent.snapshot().entrySet()) {
            if (entry.getValue().equals(memeId)) {
                memeByContent.remove(entry.getKey());
            }
        }
    }
}
