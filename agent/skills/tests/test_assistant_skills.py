"""SVC-MCP-SKILLS, DEPLOY-AGENT-SKILLS — one contract, served to every client.

The skills have readers that must not diverge: the server, which serves them to
an MCP client such as Genie One, and the deploy, which publishes the same files to Genie One and Genie Code. The
transport half is pinned in the server's `test_assistant_server.py`; what is pinned here is the loader and the
FILE it reads — a skill folder whose frontmatter is missing or names another skill.
"""
from __future__ import annotations

import re

import pytest

from cql_databricks.agent import skills
from cql_databricks_explorer.specification.explain.narrative_check import BANNED_PHRASES, BANNED_WORDS


class TestRegistry:
    def test_every_published_skill_resolves_to_a_real_file(self):
        # The failure this catches: a directory rename that updates the prose references and leaves
        # the registry pointing at nothing. Nothing imports the path, so it fails first for an agent.
        for skill in skills.list_skills():
            assert skill.path.is_file(), f"{skill.name} points at {skill.path}, which does not exist"

    def test_the_catalog_tells_an_agent_when_to_reach_for_the_skill(self):
        # Catalog copy is what a client chooses on before spending the tokens on a body, so a
        # description that only names the skill again has cost the tier split its whole point.
        for skill in skills.list_skills():
            assert len(skill.description) > 80, f"{skill.name}'s description is too thin to choose on"

    def test_the_published_skills_are_the_explain_contract_the_research_workflows_the_import_and_the_job(self):
        assert [s.name for s in skills.list_skills()] == [
            "clinical-explain", "cql-authoring", "explain-cql", "import-quality-measures", "measure-job",
            "population-question", "what-if"]

    def test_the_measure_job_skill_names_only_api_that_exists(self):
        """AGENT-MEASURE-JOB-SKILL — the skill's code calls the client and SDK by name, so a rename there breaks
        the skill silently. Each name it uses must still exist."""
        from databricks.sdk.service import jobs

        from cql_databricks.compiler.cql import CqlQuery
        from cql_databricks.compiler.providers import DatasetRecipe, PipelinePlan

        body = skills.get_skill("measure-job")
        for call in ("compile_pipeline()", "with_measurement_period(", "plan.datasets", "r.name", "r.reads",
                     "r.query", "jobs.SqlTask(", "jobs.SqlTaskFile(", "jobs.Source.WORKSPACE",
                     "jobs.TaskDependency(", "w.jobs.create("):
            assert call in body, call
        assert hasattr(CqlQuery, "compile_pipeline") and hasattr(CqlQuery, "with_measurement_period")
        assert "datasets" in PipelinePlan.__dataclass_fields__
        assert {"name", "reads", "query"} <= set(DatasetRecipe.__dataclass_fields__)
        assert jobs.Source.WORKSPACE and jobs.SqlTask and jobs.SqlTaskFile and jobs.TaskDependency

    def test_the_measure_job_skill_recommends_the_job_and_names_the_other_paths(self):
        """AGENT-MEASURE-JOB-SKILL — the Job is the recommended path; materialize() and SDP are named, each with
        what it does differently."""
        body = skills.get_skill("measure-job")
        assert "recommended path" in body
        assert "materialize()" in body and "Spark Declarative Pipeline" in body
        assert "show the user" in body.lower()

    def test_the_import_skill_carries_no_deployment_placeholder(self):
        """CONTENT-IMPORT-SKILL — served verbatim over MCP, so it finds the deployment's values itself."""
        body = skills.get_skill("import-quality-measures")
        assert "__CQL_DATABRICKS_" not in body
        assert "cql_databricks.data_bindings.measure_import" in body

    def test_every_research_skill_runs_without_review_and_offers_the_cql_that_ran(self):
        """AGENT-CQL-REVIEW — the skills that lead to running CQL run it unreviewed, then offer the CQL that ran."""
        for name in ("what-if", "cql-authoring", "population-question"):
            body = " ".join(skills.get_skill(name).lower().split())
            assert "offer to show" in body and "cql that ran" in body, name
            for gate in ("review with them before it runs", "run only after the user agrees",
                         "review the cql with the user before running it"):
                assert gate not in body, (name, gate)

    def test_every_route_a_skill_names_is_one_the_explorer_serves(self):
        """SVC-MCP-SKILLS — a skill is served verbatim, so a route it names that the Explorer no longer serves
        fails first for an agent, as a 404. `EXPECTED` is the Explorer's route table, which its own test holds
        equal to what the App serves. Placeholders (`<name>`, `{name}`) match any path parameter."""
        from cql_databricks_explorer.tests.test_app_routes import EXPECTED

        def shape(path: str) -> str:
            return re.sub(r"<[^>]+>|\{[^}]+\}", "{}", path)

        served = {shape(path) for path, _verb in EXPECTED}
        named = [(skill.name, path) for skill in skills.list_skills()
                 for path in re.findall(r"/api/[^\s`'\")]+", skill.read())]
        assert named, "no skill names a route, so this test checks nothing"
        for name, path in named:
            assert shape(path) in served, f"{name} names {path}, which the Explorer does not serve"

    def test_the_what_if_skill_is_never_called_an_experiment(self):
        """The workflow's user-facing name is what-if: "experiment" reads as a beta feature."""
        assert "experiment" not in skills.get_skill("what-if").lower().replace("agent-inline-experiments", "")


class TestSkillFile:
    """A skill is its folder's ``SKILL.md``: frontmatter naming the folder, over the body."""

    def test_every_skill_opens_with_frontmatter_naming_its_folder(self):
        for skill in skills.list_skills():
            assert skill.read().startswith(f"---\nname: {skill.path.parent.name}\ndescription: \""), skill.name

    def test_a_quoted_description_is_read_unescaped(self):
        assert '"what was the exclusion criteria?"' in skills.SKILLS["explain-cql"].description

    def test_a_file_without_frontmatter_fails_loudly(self, tmp_path):
        path = tmp_path / "no-frontmatter" / "SKILL.md"
        path.parent.mkdir()
        path.write_text("# A body with no frontmatter\n", encoding="utf-8")
        with pytest.raises(skills.SkillFileError, match="must open with"):
            skills._load(path)

    def test_a_file_naming_another_skill_fails_loudly(self, tmp_path):
        path = tmp_path / "what-if" / "SKILL.md"
        path.parent.mkdir()
        path.write_text('---\nname: explain-cql\ndescription: "x"\n---\n', encoding="utf-8")
        with pytest.raises(skills.SkillFileError, match="its folder's"):
            skills._load(path)


class TestGetSkill:
    def test_the_body_is_the_file_verbatim(self):
        # SPEC-EXPLAIN-VOICE — verbatim is the requirement, not the convenient implementation. What a
        # person reads, what the deploy publishes and what the agent is served have to be the same
        # bytes, which they are not if this ever summarises or trims.
        skill = skills.SKILLS["clinical-explain"]
        assert skills.get_skill("clinical-explain") == skill.path.read_text(encoding="utf-8")

    def test_it_is_the_voice_contract_and_not_some_other_file(self):
        body = skills.get_skill("clinical-explain")
        assert "Writing the narrative for a clinical measure" in body
        assert "SPEC-EXPLAIN-VOICE" in body

    def test_an_unknown_name_fails_loudly_and_says_what_is_published(self):
        # KNOWLEDGE-FAIL-LOUD: answering "" would have the model write prose against no contract at
        # all, with the absence invisible in the output. The error names the alternatives because its
        # reader is a model that can act on them.
        with pytest.raises(skills.UnknownSkillError) as caught:
            skills.get_skill("clinical-narrative")
        assert "clinical-explain" in str(caught.value)
        assert "list_skills" in str(caught.value)


class TestCheckedVocabulary:
    """SPEC-EXPLAIN-VOICE — the skill lists the words and phrases the check flags, and the two lists are equal.

    The check (`narrative_check.BANNED_WORDS`, `BANNED_PHRASES`) is what runs on a measure's tags. The skill is
    what the author reads, so the list the author reads must be the list the check runs.
    """

    @staticmethod
    def _block_under(body: str, heading: str) -> list[str]:
        assert body.count(f"\n{heading}\n") == 1, f"the skill needs exactly one {heading!r} section"
        after = body.split(f"\n{heading}\n", 1)[1]
        match = re.search(r"```text\n(.*?)\n```", after, re.S)
        assert match, f"the {heading!r} section has no ```text block"
        return [line.strip() for line in match.group(1).splitlines() if line.strip()]

    def test_the_checked_words_block_equals_the_check_words(self):
        body = skills.get_skill("clinical-explain")
        assert self._block_under(body, "### Checked words") == list(BANNED_WORDS)

    def test_the_checked_phrases_block_equals_the_check_phrases(self):
        body = skills.get_skill("clinical-explain")
        assert self._block_under(body, "### Checked phrases") == list(BANNED_PHRASES)
