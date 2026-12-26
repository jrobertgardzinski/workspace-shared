package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.test.Memes.Meme;
import com.jrobertgardzinski.orchestration.test.contract.StepByStepContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.util.List;

/** The StepByStep contract on upload-then-save, repaired by the orphan clean-up: how a service uses it. */
class UploadThenSaveContractTest extends StepByStepContract<String, String> {

    @Override
    protected World<String, String> world() {
        FakeTransactions transactions = new FakeTransactions();
        InMemoryTable<String, String> images = new InMemoryTable<>(transactions);
        InMemoryTable<String, Meme> memes = new InMemoryTable<>(transactions);

        return new World<>() {
            @Override
            public FakeTransactions transactions() {
                return transactions;
            }

            @Override
            public StepByStep<String, String> orchestration() {
                return new Memes.UploadThenSave(transactions, images, memes);
            }

            @Override
            public String input() {
                return "meme-1";
            }

            @Override
            public void repair(OrchestrationRunner runner) {
                runner.run(new Memes.CleanUpOrphanImages(images, memes), null);
            }

            @Override
            public boolean allDone() {
                return images.find("meme-1").isPresent() && memes.find("meme-1").isPresent();
            }

            @Override
            public boolean noneDone() {
                return images.all().isEmpty() && memes.all().isEmpty();
            }

            @Override
            public Object state() {
                return List.of(images.snapshot(), memes.snapshot());
            }
        };
    }
}
