package io.nop.ib.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * F-part5-03 guard: the {@code projectDir} filter of {@link ServiceCore#recentJobs(int,
 * String, String)} must normalize the query exactly like {@code submit()} does
 * ({@code discoverRepoRoot(...).toRealPath()}), so a symlink or trailing-slash
 * query still finds jobs recorded under the canonical repo root.
 */
class TestRecentJobsProjectDirFilter {

    @Test
    void filterNormalizesSymlinkAndTrailingSlashQueries() throws Exception {
        Path repo = fixtureProject();
        Path linkParent = Files.createTempDirectory("ib-filter-link");
        Path link = linkParent.resolve("repo-link");
        Files.createSymbolicLink(link, repo.toRealPath());

        ServiceCore core = new ServiceCore(4, new ProjectQueue(),
                (args, engine, root, out, err, workerBudget) -> 0);
        core.submit(repo.toString(), "status", List.of(), false);

        assertEquals(1, core.recentJobs(10, null, repo.toString()).size(),
                "exact canonical path still matches");
        assertEquals(1, core.recentJobs(10, null, repo + "/").size(),
                "trailing slash matches the same root");
        assertEquals(1, core.recentJobs(10, null, link.toString()).size(),
                "a symlink to the repo must resolve to the same lane root");
        assertEquals(0, core.recentJobs(10, null, linkParent.toString()).size(),
                "a non-Maven dir cannot match any job");
        assertEquals(1, core.recentJobs(10, null).size(),
                "no filter returns everything");
    }

    @Test
    void filterAppliesPerRootWhenTwoProjectsHaveJobs() throws Exception {
        Path repoA = fixtureProject();
        Path repoB = fixtureProject();
        ServiceCore core = new ServiceCore(4, new ProjectQueue(),
                (args, engine, root, out, err, workerBudget) -> 0);
        core.submit(repoA.toString(), "status", List.of(), false);
        core.submit(repoB.toString(), "status", List.of(), false);

        assertEquals(1, core.recentJobs(10, null, repoA.toString()).size(),
                "filter selects only the requested root");
        assertEquals(repoA.toString(), core.recentJobs(10, null, repoA.toString()).get(0).get("projectDir"));
    }

    private Path fixtureProject() throws Exception {
        Path repo = Files.createTempDirectory("ib-filter");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        return repo.toRealPath();
    }
}
