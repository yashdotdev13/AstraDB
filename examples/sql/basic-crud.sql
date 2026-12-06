-- 1. Insert multiple users
INSERT INTO users (id, name, age)
VALUES
    (101, 'Aarav', 22),
    (102, 'Riya', 23),
    (103, 'Kabir', 24);

-- 2. Fetch all users
SELECT * FROM users;

-- 3. Fetch users older than 22
SELECT * FROM users WHERE age > 22;

-- 4. Update a user's age
UPDATE users SET age = 25 WHERE id = 101;

-- 5. Delete a user
DELETE FROM users WHERE id = 103;

-- 6. Verify final records
SELECT * FROM users;
