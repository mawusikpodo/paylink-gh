-- Made-up banks and account holders for tests and demos; none is a real bank or person.
INSERT INTO bank (code, name) VALUES
    ('300301', 'Volta Commercial Bank'),
    ('300302', 'Ashanti Savings Bank'),
    ('300303', 'Coastal Trust Bank'),
    ('300304', 'Northern Rural Bank');

INSERT INTO bank_account (bank_code, number, holder_name, status) VALUES
    ('300301', '1010000000011', 'Kofi Agyeman Boateng', 'ACTIVE'),
    ('300301', '1010000000029', 'Efua Mensah', 'ACTIVE'),
    ('300301', '1010000000037', 'Yaw Darko', 'CLOSED'),
    ('300302', '2020000000014', 'Akosua Owusu', 'ACTIVE'),
    ('300302', '2020000000022', 'Kwame Asante', 'ACTIVE'),
    ('300303', '3030000000017', 'Abena Frimpong', 'ACTIVE'),
    ('300303', '3030000000025', 'Kojo Annan Sackey', 'ACTIVE'),
    ('300304', '4040000000010', 'Adwoa Nyarko', 'ACTIVE');
