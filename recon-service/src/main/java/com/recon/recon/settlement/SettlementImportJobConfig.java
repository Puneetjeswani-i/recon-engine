package com.recon.recon.settlement;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.SkipListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.file.FlatFileItemReader;
import org.springframework.batch.infrastructure.item.file.builder.FlatFileItemReaderBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The import job: one chunk-oriented step, read → parse/normalize → write, 1,000 lines per transaction.
 *
 * <p>Restartability comes from two things working together:
 * <ul>
 *   <li>the reader is an ItemStream: after each committed chunk Spring Batch saves "read N lines" in
 *       BATCH_STEP_EXECUTION_CONTEXT, in the SAME transaction as the chunk's rows. A restart skips those N;</li>
 *   <li>UNIQUE (file_id, line_number) + ON CONFLICT DO NOTHING as the safety net.</li>
 * </ul>
 */
@Configuration
public class SettlementImportJobConfig {

    public static final String JOB = "settlementImport";
    static final int CHUNK = 1_000;

    @Bean
    Job settlementImportJob(JobRepository jobs, Step importLines) {
        return new JobBuilder(JOB, jobs).start(importLines).build();
    }

    @Bean
    Step importLines(JobRepository jobs, PlatformTransactionManager tx, FlatFileItemReader<RawLine> settlementReader,
                     ItemProcessor<RawLine, SettlementLine> settlementParser, SettlementLineWriter writer,
                     SkipListener<RawLine, SettlementLine> rejectRecorder,
                     @Value("${recon.settlement.max-skip-lines:1000000}") long maxSkips) {
        return new StepBuilder("importLines", jobs)
                .<RawLine, SettlementLine>chunk(CHUNK)
                .transactionManager(tx)
                .reader(settlementReader)
                .processor(settlementParser)
                .writer(writer)
                .faultTolerant()
                .skip(InvalidLineException.class)
                .skipLimit(maxSkips)        // the per-file 1% rule is checked by SettlementImporter; this is a backstop
                .listener(rejectRecorder)
                .build();
    }

    /** Step-scoped: a new reader per run, pointing at the file named in the job parameters. */
    @Bean
    @StepScope
    FlatFileItemReader<RawLine> settlementReader(@Value("#{jobParameters['path']}") String path) {
        return new FlatFileItemReaderBuilder<RawLine>()
                .name("settlementReader")             // key under which its progress is saved
                .resource(new FileSystemResource(path))
                .encoding("UTF-8")
                .linesToSkip(1)                       // the header, checked before the job starts
                .lineMapper((line, lineNumber) -> new RawLine(lineNumber, line))
                .build();
    }

    @Bean
    @StepScope
    ItemProcessor<RawLine, SettlementLine> settlementParser(@Value("#{jobParameters['fileId']}") Long fileId) {
        return line -> HdfcLineParser.parse(fileId, line);
    }

    /** A skipped line is recorded with its reason, in the chunk's transaction. */
    @Bean
    @StepScope
    SkipListener<RawLine, SettlementLine> rejectRecorder(JdbcClient jdbc, @Value("#{jobParameters['fileId']}") Long fileId) {
        return new SkipListener<>() {
            @Override
            public void onSkipInProcess(RawLine line, Throwable reason) {
                jdbc.sql("""
                                INSERT INTO settlement_rejects (file_id, line_number, raw, reason)
                                VALUES (:file, :line, :raw, :reason)
                                ON CONFLICT (file_id, line_number) DO NOTHING""")
                        .param("file", fileId)
                        .param("line", line.lineNumber())
                        .param("raw", line.text())
                        .param("reason", reason.getMessage())
                        .update();
            }
        };
    }
}
