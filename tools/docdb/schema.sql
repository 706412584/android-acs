-- AndroidIDE-ACS documentation.db schema v3（与 CoGo v3 兼容）。
-- 由 tools/docdb/build.py 创建；App 运行时只读（插件贡献为唯一受控写入，见 04 专题）。
-- 参考：CodeOnTheGo docs/documentation-database.md（GPL-3.0）。

PRAGMA foreign_keys = ON;

CREATE TABLE Content (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    path TEXT NOT NULL,
    languageID INTEGER NOT NULL,
    content BLOB NOT NULL,
    contentTypeID INTEGER NOT NULL,
    templateId INTEGER,
    FOREIGN KEY (languageID) REFERENCES Languages(id),
    FOREIGN KEY (contentTypeID) REFERENCES ContentTypes(id),
    UNIQUE(path)
);

CREATE TABLE Languages (
    id INTEGER PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE ContentTypes (
    id INTEGER PRIMARY KEY,
    value TEXT NOT NULL,
    compression TEXT NOT NULL
);

CREATE TABLE Templates (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    content BLOB NOT NULL,
    UNIQUE(name)
);

CREATE TABLE TooltipTexts (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    summary TEXT NOT NULL,
    detail TEXT NOT NULL
);

CREATE TABLE TooltipCategories (
    id INTEGER PRIMARY KEY,
    category TEXT NOT NULL
);

CREATE TABLE Tooltips (
    id INTEGER NOT NULL,
    categoryId INTEGER NOT NULL,
    tag TEXT NOT NULL,
    PRIMARY KEY (categoryId, tag),
    FOREIGN KEY (categoryId) REFERENCES TooltipCategories(id),
    FOREIGN KEY (id) REFERENCES TooltipTexts(id)
) WITHOUT ROWID;

CREATE TABLE TooltipButtonNumbers (
    id INTEGER PRIMARY KEY
);

CREATE TABLE TooltipButtonDescriptions (
    id INTEGER PRIMARY KEY,
    description TEXT NOT NULL
);

CREATE TABLE TooltipButtonUris (
    id INTEGER PRIMARY KEY,
    uri TEXT NOT NULL
);

CREATE TABLE TooltipButtons (
    tooltipId INTEGER NOT NULL,
    buttonNumberId INTEGER NOT NULL,
    descriptionId INTEGER NOT NULL,
    uriId INTEGER NOT NULL,
    PRIMARY KEY (tooltipId, buttonNumberId),
    FOREIGN KEY (tooltipId) REFERENCES TooltipTexts(id),
    FOREIGN KEY (buttonNumberId) REFERENCES TooltipButtonNumbers(id),
    FOREIGN KEY (descriptionId) REFERENCES TooltipButtonDescriptions(id),
    FOREIGN KEY (uriId) REFERENCES TooltipButtonUris(id)
) WITHOUT ROWID;

CREATE TABLE DocumentationDatabaseVersion (
    major INTEGER NOT NULL,
    minor INTEGER NOT NULL,
    patch INTEGER NOT NULL,
    who TEXT,
    comment TEXT,
    changeTime INTEGER NOT NULL
);

CREATE TABLE CompressionDictionary (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    data BLOB NOT NULL
);

CREATE TABLE BookCategories (
    id INTEGER PRIMARY KEY,
    category TEXT NOT NULL,
    description TEXT
);

CREATE TABLE Bookshelf (
    contentID INTEGER NOT NULL,
    bookCategoryID INTEGER NOT NULL,
    title TEXT,
    description TEXT,
    PRIMARY KEY (contentID, bookCategoryID),
    FOREIGN KEY (contentID) REFERENCES Content(id),
    FOREIGN KEY (bookCategoryID) REFERENCES BookCategories(id)
);

CREATE TABLE LastChange (
    documentationSet TEXT NOT NULL,
    changeTime INTEGER NOT NULL,
    who TEXT
);
