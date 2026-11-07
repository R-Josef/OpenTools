package io.opentools.ui;

import java.util.List;

/**
 * Ready-to-edit workflow examples. Paths are placeholders under the project.
 */
final class WorkflowExamples {
    /**
     * One named example.
     *
     * @param name display name
     * @param json workflow JSON
     */
    record Example(String name, String json) {
    }

    private WorkflowExamples() {
    }

    /**
     * Returns the built-in examples.
     *
     * @return examples in display order
     */
    static List<Example> all() {
        return List.of(
                new Example("FASTA QC", """
                        {
                          "name": "FASTA QC",
                          "continueOnError": false,
                          "steps": [
                            {
                              "id": "stats",
                              "toolId": "fasta.stats",
                              "parameters": {"input": "data/sequences.fa"}
                            },
                            {
                              "id": "preview",
                              "toolId": "table.preview",
                              "parameters": {"input": {"$output": "stats.out"}}
                            }
                          ]
                        }
                        """),
                new Example("FASTA Filter and Split", """
                        {
                          "name": "FASTA Filter and Split",
                          "continueOnError": false,
                          "steps": [
                            {
                              "id": "filter",
                              "toolId": "fasta.filter",
                              "parameters": {
                                "input": "data/sequences.fa",
                                "includeRegex": ".",
                                "minLength": 200
                              }
                            },
                            {
                              "id": "split",
                              "toolId": "fasta.split",
                              "parameters": {
                                "input": {"$output": "filter.fasta"},
                                "recordsPerFile": 100
                              }
                            },
                            {
                              "id": "firstPartStats",
                              "toolId": "fasta.stats",
                              "parameters": {
                                "input": {"$output": "split.parts", "index": 0}
                              }
                            }
                          ]
                        }
                        """),
                new Example("Local BLAST Review", """
                        {
                          "name": "Local BLAST Review",
                          "continueOnError": false,
                          "steps": [
                            {
                              "id": "blast",
                              "toolId": "alignment.blast.local",
                              "parameters": {
                                "query": "data/query.fa",
                                "subject": "data/subject.fa",
                                "evalue": 0.00001,
                                "maxTargetSeqs": 10,
                                "threads": 4
                              }
                            },
                            {
                              "id": "bestHits",
                              "toolId": "table.preview",
                              "parameters": {
                                "input": {"$output": "blast.bestHits"}
                              }
                            }
                          ]
                        }
                        """),
                new Example("Differential Expression", """
                        {
                          "name": "Differential Expression",
                          "continueOnError": false,
                          "steps": [
                            {
                              "id": "normalize",
                              "toolId": "expression.normalize",
                              "parameters": {
                                "input": "data/counts.tsv",
                                "method": "TAU"
                              }
                            },
                            {
                              "id": "differential",
                              "toolId": "expression.differential",
                              "parameters": {
                                "input": {"$output": "normalize.out"},
                                "groups": "data/groups.tsv",
                                "test": "WELCH_T",
                                "log2": false
                              }
                            },
                            {
                              "id": "preview",
                              "toolId": "table.preview",
                              "parameters": {
                                "input": {"$output": "differential.out"}
                              }
                            }
                          ]
                        }
                        """),
                new Example("GO Enrichment Review", """
                        {
                          "name": "GO Enrichment Review",
                          "continueOnError": false,
                          "steps": [
                            {
                              "id": "go",
                              "toolId": "go.enrich",
                              "parameters": {
                                "annotations": "data/gene-go.tsv",
                                "genes": "data/target-genes.txt",
                                "background": "data/background-genes.txt",
                                "propagate": true
                              }
                            },
                            {
                              "id": "preview",
                              "toolId": "table.preview",
                              "parameters": {
                                "input": {"$output": "go.out"}
                              }
                            }
                          ]
                        }
                        """)
        );
    }
}
