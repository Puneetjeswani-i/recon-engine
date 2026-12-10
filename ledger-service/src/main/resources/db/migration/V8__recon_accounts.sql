-- M8: accounts that reconciliation adjustments post to (approved by a checker in recon-service, never by one person).
INSERT INTO accounts (code, name, type, currency) VALUES
    ('recon_write_off',          'Written off: the bank never paid it',              'EXPENSE',   'INR'),
    ('recon_suspense',           'Bank paid it, we don''t know what for (yet)',      'LIABILITY', 'INR'),
    ('bank_overpayment_payable', 'Bank paid twice: owed back to the bank',           'LIABILITY', 'INR');
